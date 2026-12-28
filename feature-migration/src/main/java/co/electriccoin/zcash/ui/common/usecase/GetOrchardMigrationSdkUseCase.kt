package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import kotlinx.coroutines.flow.first
import cash.z.ecc.android.sdk.InternalTestingApi
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.TransferAttemptOutcome
import cash.z.ecc.android.sdk.NoteSplitProposal
import cash.z.ecc.android.sdk.OrchardMigrationSdk
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.migration.BuildConfig
import co.electriccoin.zcash.migration.migrationLog
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.MigrationGateBypassStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider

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
 * [AccountDataSource.getSelectedAccount]) and throws if no wallet is persisted by then — a wallet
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
    private val transportGate: WalletSdkTransportGate,
) {
    /** Resolves the SDK for the currently selected wallet account. */
    suspend operator fun invoke(): OrchardMigrationSdk =
        checkNotNull(buildFor(getSelectedWalletAccount())) { "Wallet transport is not ready" }

    /**
     * Workers retry until the wallet and accounts load. A hydrated account list can confirm that
     * the migration owner is gone. Explicit wallet reset cancels all wallet work.
     */
    suspend fun lookup(accountKeyId: String): MigrationSdkLookup {
        val generation = persistableWalletProvider.readGeneration.value
        val wallet = persistableWalletProvider.getPersistableWallet()
            ?: return MigrationSdkLookup.NotReady
        if (!transportGate.isVerified(generation)) return MigrationSdkLookup.NotReady
        val accounts = accountDataSource.allAccounts.value
        if (accounts.isNullOrEmpty()) return MigrationSdkLookup.NotReady // boot race — accounts not loaded yet
        val account = accounts.findByAccountKeyId(accountKeyId)
        if (account == null) {
            // A missing receiver is not a removal. Cancellation also clears the reminder and alarm.
            val complete = accountDataSource.completeAccounts.first()
            return if (!complete.isNullOrEmpty() && complete.findByAccountKeyId(accountKeyId) == null) {
                MigrationSdkLookup.Gone
            } else {
                MigrationSdkLookup.NotReady
            }
        }
        val sdk = buildFor(wallet, account.sdkAccount.accountUuid, generation) ?: return MigrationSdkLookup.NotReady
        return MigrationSdkLookup.Ready(sdk)
    }

    /**
     * Resolves the SDK for the account identified by [accountKeyId] (its
     * [co.electriccoin.zcash.ui.common.model.toStorageKeyId] value), or `null` if no such account
     * exists or there is no persisted wallet. [lookup] is the boot-race-aware alternative for
     * self-rechaining workers; this one-shot form suits callers that already know the account
     * must exist right now and simply degrade on absence.
     */
    suspend operator fun invoke(accountKeyId: String): OrchardMigrationSdk? {
        val account =
            accountDataSource.resolvedRows(accountKeyId).first().findByAccountKeyId(accountKeyId) ?: run {
                migrationLog("GetOrchardMigrationSdk: account unavailable")
                return null
            }
        return buildFor(account)
    }

    internal suspend fun fromHydratedAccounts(accountKeyId: String): OrchardMigrationSdk? {
        val account = accountDataSource.allAccounts.value?.findByAccountKeyId(accountKeyId)
            ?: accountDataSource.completeAccounts.first()?.findByAccountKeyId(accountKeyId)
        return account?.let { buildFor(it) }
    }

    // Sync and worker repair need only a registered spendable owner, even during receiver derivation.
    internal suspend fun forRegisteredOwner(accountKeyId: String): OrchardMigrationSdk? =
        accountDataSource.membership.value?.spendableIds
            ?.singleOrNull { it.toStorageKeyId() == accountKeyId }
            ?.let { buildFor(it) }

    private suspend fun buildFor(account: WalletAccount): OrchardMigrationSdk? =
        buildFor(account.sdkAccount.accountUuid)

    private suspend fun buildFor(account: AccountUuid): OrchardMigrationSdk? {
        val generation = persistableWalletProvider.readGeneration.value
        if (!transportGate.isVerified(generation)) return null
        return persistableWalletProvider.getPersistableWallet()?.let { buildFor(it, account, generation) }
    }

    @OptIn(InternalTestingApi::class)
    private suspend fun buildFor(
        wallet: PersistableWallet,
        account: AccountUuid,
        readGeneration: Long,
    ): OrchardMigrationSdk? {
        if (readGeneration != persistableWalletProvider.readGeneration.value ||
            !transportGate.isVerified(readGeneration)
        ) return null
        return OrchardMigrationSdk
            .new(
                appContext = context,
                zcashNetwork = wallet.network,
                lightWalletEndpoint = wallet.endpoint,
                account = account,
            ).also {
                if (BuildConfig.DEBUG) {
                    it.setMigrationNetworkUpgradeGateBypass(gateBypassStorage.isEnabled())
                }
            }.let { RoutedMigrationSdk(it, persistableWalletProvider, wallet.endpoint, readGeneration) }
    }
}

// A scheduled transfer may wait through a server change. Recheck after each delay, including retries.
internal class RoutedMigrationSdk(
    private val delegate: OrchardMigrationSdk,
    private val wallet: PersistableWalletProvider,
    private val endpoint: LightWalletEndpoint,
    private val generation: Long,
) : OrchardMigrationSdk by delegate {
    override suspend fun executeNextPendingTransfer(options: NetworkPrivacyOptions, useEstimatedTip: Boolean) =
        wallet.onMigrationRoute(endpoint, generation) { delegate.executeNextPendingTransfer(options, useEstimatedTip) }

    suspend fun executeOnCurrentRoute(options: NetworkPrivacyOptions, permits: () -> Boolean) =
        wallet.onMigrationRoute(endpoint, generation) { delegate.executeScheduled(options, permits) }

    override suspend fun submitNoteSplit(proposal: NoteSplitProposal, usk: UnifiedSpendingKey) =
        wallet.onMigrationRoute(endpoint, generation) { delegate.submitNoteSplit(proposal, usk) }

    override suspend fun storeSignedNoteSplitPczt(signedPczt: Pczt, options: NetworkPrivacyOptions) =
        wallet.onMigrationRoute(endpoint, generation) { delegate.storeSignedNoteSplitPczt(signedPczt, options) }
}

// Route validation may suspend. Check the quiet gap inside the route, just before native entry.
internal suspend fun OrchardMigrationSdk.executeScheduled(
    options: NetworkPrivacyOptions,
    permits: () -> Boolean,
): TransferAttemptOutcome = when {
    this is RoutedMigrationSdk -> executeOnCurrentRoute(options, permits)
    !permits() -> TransferAttemptOutcome.NothingDue
    else -> executeNextPendingTransfer(options, useEstimatedTip = true)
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

    /** The loaded wallet account list no longer includes the migration owner. */
    data object Gone : MigrationSdkLookup

    /** Persistence/SDK not reachable yet (typically right after an app update/reboot) — retry. */
    data object NotReady : MigrationSdkLookup
}
