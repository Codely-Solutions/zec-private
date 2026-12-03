package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.InternalTestingApi
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.migration.BuildConfig
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.provider.LightWalletEndpointProvider
import co.electriccoin.zcash.ui.common.provider.MigrationGateBypassStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.effectiveEndpoint
import co.electriccoin.zcash.work.MigrationAccountRetirement
import kotlinx.coroutines.CancellationException

/**
 * Resolves the real, Rust-backed [OrchardMigrationSdk] for the wallet account the migration flow
 * is actually running against.
 *
 * [OrchardMigrationSdk.new] needs the wallet's network and lightwalletd endpoint (only known once
 * a wallet exists — read from [PersistableWalletProvider]) and the specific account (whichever one
 * is currently selected in the app — Zodl/Keystone or Zashi — via [GetSelectedWalletAccountUseCase],
 * never auto-picked by the SDK itself). This use case is the single seam combining all three, so
 * every migration call site injects just this instead of wiring them separately.
 *
 * The no-arg [invoke] returns non-null: it suspends until a selected account exists (see
 * [AccountDataSource.getSelectedAccount]) and throws if the current wallet is unavailable — a wallet
 * is a precondition for every migration flow, so callers treat absence as a programming error
 * rather than a state to branch on. Callers on general, wallet-independent code paths
 * (`CheckMigrationRecoveryUseCase` runs on every `MainActivity` launch, including a fresh install
 * before onboarding) must therefore gate on wallet existence BEFORE calling this — the account
 * wait would otherwise suspend them indefinitely on a wallet-less install.
 *
 * Unlike `WalletCoordinatorFactory`'s own `OrchardMigrationSdk.new(... account = null)` call (which
 * gates sync before any `Synchronizer`/account selection exists), this always resolves a real
 * selected account whenever a wallet exists.
 *
 * An explicit-account overload [invoke(accountKeyId)] is provided for contexts where the account
 * is known by its storage key ID (e.g. [co.electriccoin.zcash.work.MigrationWorker]) rather than
 * being read from the current selection.
 */
class GetOrchardMigrationSdkUseCase(
    private val context: Context,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val accountDataSource: AccountDataSource,
    private val gateBypassStorage: MigrationGateBypassStorageProvider,
    private val endpoints: LightWalletEndpointProvider,
    private val walletTor: IsTorEnabledStorageProvider,
) {
    /** Resolves the SDK for the currently selected wallet account. */
    suspend operator fun invoke(): OrchardMigrationSdk =
        getSelectedWalletAccount().let { account ->
            check(!MigrationAccountRetirement.blocks(account.sdkAccount.accountUuid.toStorageKeyId())) {
                "The migration account has been removed"
            }
            val wallet = checkNotNull(persistableWalletProvider.getPersistableWallet(requireSdkAdmission = true)) {
                "Wallet is unavailable"
            }
            buildFor(account, wallet)
        }

    /**
     * Like [invoke], but distinguishes WHY the SDK is unavailable so self-rechaining workers can
     * tell a boot race (retry) from a deleted wallet / disconnected account (kill the chain —
     * a worker retrying forever for an account that no longer exists is a zombie).
     */
    @Suppress("TooGenericExceptionCaught") // Workers retry temporary storage and native SDK acquisition errors.
    suspend fun lookup(accountKeyId: String): MigrationSdkLookup {
        if (MigrationAccountRetirement.blocks(accountKeyId)) return MigrationSdkLookup.RemovalManaged
        val result = try {
            val wallet = persistableWalletProvider.getPersistableWallet(requireSdkAdmission = true)
            when {
                wallet != null -> lookupPersistedAccount(accountKeyId, wallet)
                persistableWalletProvider.getPersistableWallet() == null -> MigrationSdkLookup.Gone
                else -> MigrationSdkLookup.NotReady
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            migrationLog("Migration worker SDK unavailable (${e.javaClass.simpleName}).")
            MigrationSdkLookup.NotReady
        }
        return MigrationAccountRetirement.admit(accountKeyId) { result } ?: MigrationSdkLookup.RemovalManaged
    }

    private suspend fun lookupPersistedAccount(accountKeyId: String, wallet: PersistableWallet): MigrationSdkLookup {
        val accounts = accountDataSource.allAccounts.value ?: return MigrationSdkLookup.NotReady
        val account = accounts.findByAccountKeyId(accountKeyId)
        return when {
            accounts.isEmpty() -> MigrationSdkLookup.NotReady
            account == null -> MigrationSdkLookup.Gone
            else -> MigrationSdkLookup.Ready(buildFor(account, wallet))
        }
    }

    /**
     * Resolves the SDK for the account identified by [accountKeyId] (its
     * [co.electriccoin.zcash.ui.common.model.toStorageKeyId] value), or `null` if no such account
     * exists or wallet admission is closed. [lookup] is the boot-race-aware alternative for
     * self-rechaining workers; this one-shot form suits callers that already know the account
     * must exist right now and simply degrade on absence.
     */
    suspend operator fun invoke(accountKeyId: String): OrchardMigrationSdk? =
        resolveAccount(accountKeyId) { accountDataSource.getAllAccounts() }

    /** Foreground recovery has already waited for hydration and must release its mutex on withdrawal. */
    internal suspend fun fromHydratedAccounts(accountKeyId: String): OrchardMigrationSdk? =
        resolveAccount(accountKeyId) { accountDataSource.allAccounts.value.orEmpty() }

    private suspend fun resolveAccount(
        accountKeyId: String,
        accounts: suspend () -> List<WalletAccount>,
    ): OrchardMigrationSdk? {
        if (MigrationAccountRetirement.blocks(accountKeyId)) return null
        val account = accounts().findByAccountKeyId(accountKeyId)
        return if (account == null) {
            migrationLog("GetOrchardMigrationSdk: no account for the requested migration")
            null
        } else {
            persistableWalletProvider.getPersistableWallet(requireSdkAdmission = true)?.let { wallet ->
                val sdk = buildFor(account, wallet)
                MigrationAccountRetirement.admit(accountKeyId) { sdk }
            }
        }
    }

    @OptIn(InternalTestingApi::class)
    private suspend fun buildFor(account: WalletAccount, wallet: PersistableWallet): OrchardMigrationSdk {
        val endpoint = endpoints.effectiveEndpoint(wallet.endpoint)
        // Verify wallet transport admission here while keeping the migration's saved route.
        walletTor.get()
        return OrchardMigrationSdk
            .new(
                appContext = context,
                zcashNetwork = wallet.network,
                lightWalletEndpoint = endpoint,
                account = account.sdkAccount.accountUuid,
            ).also {
                if (BuildConfig.DEBUG) {
                    it.setMigrationNetworkUpgradeGateBypass(gateBypassStorage.isEnabled())
                }
            }
    }
}

/**
 * Returns the first [WalletAccount] in the list whose
 * [co.electriccoin.zcash.ui.common.model.toStorageKeyId] matches [accountKeyId], or `null` if
 * none match.
 */
internal fun List<WalletAccount>.findByAccountKeyId(accountKeyId: String): WalletAccount? =
    firstOrNull { it.sdkAccount.accountUuid.toStorageKeyId() == accountKeyId }

/** Result of [GetOrchardMigrationSdkUseCase.lookup] — see its kdoc. */
sealed interface MigrationSdkLookup {
    data class Ready(
        val sdk: OrchardMigrationSdk
    ) : MigrationSdkLookup

    /** Account removal owns stop and rollback; the worker must leave its wake record intact. */
    data object RemovalManaged : MigrationSdkLookup

    /** The wallet or this account no longer exists — migration work must cancel itself. */
    data object Gone : MigrationSdkLookup

    /** Persistence/SDK not reachable yet (typically right after an app update/reboot) — retry. */
    data object NotReady : MigrationSdkLookup
}
