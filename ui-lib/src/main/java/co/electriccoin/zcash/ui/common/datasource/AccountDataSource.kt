package co.electriccoin.zcash.ui.common.datasource

import android.content.Context
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.InitializeException
import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountBalance
import cash.z.ecc.android.sdk.model.AccountImportSetup
import cash.z.ecc.android.sdk.model.AccountPurpose
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.UnifiedAddressRequest
import cash.z.ecc.android.sdk.model.UnifiedFullViewingKey
import cash.z.ecc.android.sdk.tool.DerivationTool
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccountBindingData
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountAlreadyExistsException
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountImportException
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailability
import co.electriccoin.zcash.ui.common.provider.StoredWalletAvailabilityRead
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.recoverableReads
import co.electriccoin.zcash.ui.common.provider.retainWhileWalletExists
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.combineToFlow
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.loggableNot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
interface AccountDataSource {
    val allAccounts: StateFlow<List<WalletAccount>?>

    val selectedAccount: Flow<WalletAccount?>

    val selectedAccountDisplay: Flow<SelectedAccountDisplay>
        get() = selectedAccount.map { account ->
            if (account == null) SelectedAccountDisplay.Checking
            else SelectedAccountDisplay(AccountSelectionReadState.VERIFIED, account)
        }

    val signingAuthorityChanges: Flow<*> get() = flowOf(Unit)

    val accountSelectionReadState: Flow<AccountSelectionAvailability>
        get() = flowOf(AccountSelectionAvailability(null, AccountSelectionReadState.VERIFIED))

    val zashiAccount: Flow<ZodlAccount?>

    suspend fun getAllAccounts(): List<WalletAccount>

    suspend fun getSelectedAccount(): WalletAccount

    /** Verifies the selected account against the SDK before approving an operation. */
    suspend fun confirmSelection(account: WalletAccount): ConfirmedAccountSelection?

    suspend fun getZashiAccount(): ZodlAccount

    suspend fun selectAccount(account: Account)

    suspend fun selectAccount(account: WalletAccount)

    suspend fun selectAccountIfAllowed(account: WalletAccount, canCommit: () -> Boolean): Boolean

    suspend fun importKeystoneAccount(
        synchronizer: Synchronizer,
        ufvk: String,
        seedFingerprint: String,
        index: Long,
        birthday: BlockHeight? = null
    ): Account

    /**
     * Imports the account a Ledger device just exported and persists its binding next to it, so a
     * later signing session knows which device and ZIP 32 account to sign with.
     */
    suspend fun importLedgerAccount(
        synchronizer: Synchronizer,
        pairing: LedgerAccountPairing,
        birthday: BlockHeight? = null
    ): Account

    /**
     * Imports [ufvk] as a view-only account named [name]. An SDK failure is reported without the
     * SDK's exception or message.
     *
     * The SDK is asked right before the import whether [ufvk] shares a component with an account the
     * wallet holds; any overlap refuses the import, so an existing account is never widened.
     *
     * @throws ViewOnlyAccountAlreadyExistsException if [ufvk] shares a component with an account the
     *         wallet holds, or the import returned an account the wallet already held. In that last
     *         case, only possible when the wallet changed between the check and the import, the SDK
     *         has already widened that account with [ufvk]; this reports it, it cannot undo it.
     * @throws ViewOnlyAccountImportException if the overlap check failed or the SDK rejected the
     *         import.
     */
    suspend fun importViewOnlyAccount(
        synchronizer: Synchronizer,
        ufvk: String,
        name: String,
        birthday: BlockHeight? = null
    ): Account

    /**
     * A best-effort request uses the selected account if it is ready, or returns null while it
     * loads. A strict request throws when it cannot obtain a fresh address from the requested account.
     */
    suspend fun requestNextShieldedAddress(
        requireFresh: Boolean = false,
        account: WalletAccount? = null,
        canRotate: (() -> Boolean)? = null,
    ): String?

    suspend fun deleteAccountIfAuthorized(account: WalletAccount, beforeDelete: () -> Boolean): Boolean

    /**
     * Stores [name] as the name of the view-only [account] in the wallet database, from where
     * [allAccounts] picks it up. Hardware-wallet and Zodl accounts are never renamed.
     *
     * @throws cash.z.ecc.android.sdk.exception.InitializeException.RenameAccountException if the SDK
     *         could not store the name.
     */
    suspend fun renameAccountIfAuthorized(
        account: ViewOnlyAccount,
        name: String,
        walletGeneration: Long,
        permits: () -> Boolean,
    ): Boolean
}

data class AccountSelectionAvailability(val generation: Long?, val state: AccountSelectionReadState)

enum class AccountSelectionReadState { CHECKING, VERIFIED, UNAVAILABLE }

data class SelectedAccountDisplay(val state: AccountSelectionReadState, val account: WalletAccount?) {
    companion object {
        val Checking = SelectedAccountDisplay(AccountSelectionReadState.CHECKING, null)
    }
}

class ConfirmedAccountSelection internal constructor(
    val isSameSelection: () -> Boolean,
    private val usesCurrentSynchronizer: () -> Boolean,
) {
    fun canOperate(): Boolean = isSameSelection() && usesCurrentSynchronizer()
}

@Suppress("TooManyFunctions")
class AccountDataSourceImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val selectedAccountUUIDProvider: SelectedAccountUUIDProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val ledgerAccountBindingProvider: LedgerAccountBindingProvider,
    private val viewOnlyContent: ViewOnlyContent,
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.IO + SupervisorJob()),
    private val accountPreferenceReads: StateFlow<Long> = MutableStateFlow(0L),
    accountWalletAvailability: Flow<StoredWalletAvailabilityRead> =
        flowOf(StoredWalletAvailabilityRead(null, StoredWalletAvailability.PRESENT)),
    private val walletTransport: WalletTransportAccess,
    private val walletWriteAccess: WalletWriteAccess,
) : AccountDataSource {
    private val log = loggableNot("AccountDataSource")

    private val requestNextShieldedAddressChannel = MutableSharedFlow<AddressRequest>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val selectedAccountRead = combine(accountWalletAvailability, accountPreferenceReads, ::Pair)
        .flatMapLatest { (wallet, generation) ->
            val currentWallet = wallet.generation == null || wallet.generation == generation
            if (currentWallet && wallet.availability == StoredWalletAvailability.PRESENT) {
                selectedAccountUUIDProvider.uuid.recoverableReads().map { SelectedAccountRead(generation, it) }
            } else {
                flowOf(null)
            }
        }.stateIn(scope, SharingStarted.Eagerly, null)

    private val currentSelection = combine(accountPreferenceReads, selectedAccountRead) { _, read ->
        read?.takeIf { it.generation == accountPreferenceReads.value }
    }

    override val accountSelectionReadState = currentSelection.map { read ->
        val state = when {
            read == null -> AccountSelectionReadState.CHECKING
            read.result.isFailure -> AccountSelectionReadState.UNAVAILABLE
            else -> AccountSelectionReadState.VERIFIED
        }
        AccountSelectionAvailability(read?.generation ?: accountPreferenceReads.value, state)
    }.distinctUntilChanged()

    private val accountRows = MutableStateFlow<List<WalletAccount>?>(null)

    /**
     * A null balances snapshot from the synchronizer propagates as null all the way through each
     * account's balance fields (never suppressed, never defaulted to zero) — a fresh wallet's
     * accounts are visible immediately, with their balances arriving once the synchronizer reports
     * them. Zero is only ever a real reported value, never a stand-in for "not loaded yet".
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val accountDisplay =
        synchronizerProvider
            .synchronizer
            .flatMapLatest { synchronizer ->
                val generation = accountPreferenceReads.value
                synchronizer
                    ?.accountsFlow
                    ?.filterNotNull()
                    ?.flatMapLatest { allSdkAccounts ->
                        allSdkAccounts
                            .map { sdkAccount ->
                                combine(
                                    combine(
                                        observeAccountBalance(synchronizer, sdkAccount),
                                        observeUnifiedAddress(synchronizer, sdkAccount),
                                        observeTransparentAddress(synchronizer, sdkAccount),
                                        observeSaplingAddress(synchronizer, sdkAccount),
                                    ) {
                                        balance,
                                        unifiedAddress,
                                        transparentAddress,
                                        saplingAddress,
                                        ->
                                        AccountSnapshot(
                                            balance = balance,
                                            unifiedAddress = unifiedAddress,
                                            transparentAddress = transparentAddress,
                                            saplingAddress = saplingAddress,
                                        )
                                    },
                                    observeLedgerBinding(sdkAccount),
                                ) { snapshot, ledgerBinding ->
                                    AccountRowInput(sdkAccount, snapshot, ledgerBinding)
                                }
                            }.combineToFlow().map { AccountRows(generation, it) }
                    }
                    ?: flowOf(null)
            }.retainWhileWalletExists(persistableWalletProvider)
            .combine(currentSelection) { snapshot, read -> publishAccountDisplay(snapshot, read) }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = SelectedAccountDisplay.Checking
            )

    override val allAccounts = accountRows.asStateFlow()
    override val selectedAccountDisplay = accountDisplay

    override val selectedAccount: Flow<WalletAccount?> =
        allAccounts
            .map { account ->
                account?.firstOrNull { it.isSelected }
            }.distinctUntilChanged()

    override val signingAuthorityChanges: Flow<*>
        get() = combine(
            selectedAccountUUIDProvider.selectionChanges,
            synchronizerProvider.synchronizer,
            walletTransport.authorityChanges,
        ) { _, synchronizer, _ -> synchronizer }

    override val zashiAccount: Flow<ZodlAccount?> =
        allAccounts
            .map { account ->
                account?.filterIsInstance<ZodlAccount>()?.firstOrNull()
            }.distinctUntilChanged()

    override suspend fun getAllAccounts() = withContext(Dispatchers.IO) { allAccounts.filterNotNull().first() }

    override suspend fun getSelectedAccount() = withContext(Dispatchers.IO) { selectedAccount.filterNotNull().first() }

    override suspend fun confirmSelection(account: WalletAccount) = withContext(Dispatchers.IO) {
        val sync = walletTransport.current(synchronizerProvider, waitForInitial = false) ?: return@withContext null
        runCatchingRecoverable {
            val selection = selectedAccountUUIDProvider.captureSelection()
            if (!synchronizerProvider.isCurrentEngine(sync)) return@runCatchingRecoverable null
            val accounts = sync.getAccounts()
            val expected = accounts.firstOrNull { it.accountUuid == account.sdkAccount.accountUuid }
            val uuid = selection.uuid?.takeIf { stored -> accounts.any { it.accountUuid == stored } }
            val selected = expected != null && isSelected(expected, uuid, accounts.size, currentAccountList = true)
            ConfirmedAccountSelection(
                isSameSelection = { selectedAccountUUIDProvider.isCurrent(selection) },
                usesCurrentSynchronizer = {
                    !walletTransport.isRetired(sync) && synchronizerProvider.isCurrentEngine(sync)
                },
            ).takeIf { selected && it.canOperate() }
        }.getOrNull()
    }

    override suspend fun getZashiAccount() = withContext(Dispatchers.IO) { zashiAccount.filterNotNull().first() }

    override suspend fun selectAccount(account: Account) =
        withContext(Dispatchers.IO) {
            selectedAccountUUIDProvider.setUUID(account.accountUuid)
        }

    override suspend fun selectAccount(account: WalletAccount) = selectAccount(account.sdkAccount)

    override suspend fun selectAccountIfAllowed(account: WalletAccount, canCommit: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            selectedAccountUUIDProvider.setUUIDIfAllowed(account.sdkAccount.accountUuid, canCommit)
        }

    @OptIn(ExperimentalStdlibApi::class)
    override suspend fun importKeystoneAccount(
        synchronizer: Synchronizer,
        ufvk: String,
        seedFingerprint: String,
        index: Long,
        birthday: BlockHeight?
    ): Account =
        withContext(Dispatchers.IO) {
            synchronizer.importAccountByUfvk(
                AccountImportSetup(
                    accountName = context.getString(R.string.accounts_keystone),
                    keySource = KEYSTONE_KEYSOURCE,
                    ufvk = UnifiedFullViewingKey(ufvk),
                    purpose =
                        AccountPurpose.Spending(
                            seedFingerprint = seedFingerprint.hexToByteArray(),
                            zip32AccountIndex = Zip32AccountIndex.new(index)
                        ),
                    birthday = birthday,
                ),
            )
        }

    /**
     * A Ledger account with no binding can never sign, so the import and the binding write are
     * all-or-nothing: if the binding cannot be stored, the just-imported account is deleted again
     * before the failure propagates, cancellation included, so the rollback runs non-cancellable.
     * It is best-effort — a failure to undo must not replace the exception that says what actually
     * went wrong.
     */
    @Suppress("TooGenericExceptionCaught")
    override suspend fun importLedgerAccount(
        synchronizer: Synchronizer,
        pairing: LedgerAccountPairing,
        birthday: BlockHeight?
    ): Account =
        withContext(Dispatchers.IO) {
            val created =
                synchronizer.importAccountByUfvk(
                    pairing.accountImportSetup(
                        accountName = context.getString(R.string.accounts_ledger),
                        birthday = birthday,
                    )
                )
            try {
                ledgerAccountBindingProvider.save(
                    accountUuid = created.accountUuid,
                    deviceIdentityEncoding = pairing.binding.deviceIdentity.encoding,
                    zip32AccountIndex = pairing.binding.zip32AccountIndex.index,
                )
            } catch (e: Exception) {
                withContext(NonCancellable) {
                    runCatching { synchronizer.deleteAccount(created.accountUuid) }
                        .onFailure { log("failed to roll back the Ledger account import (${it.javaClass.simpleName})") }
                }
                throw e
            }
            created
        }

    /**
     * The SDK lookup right before the import is the guard that keeps an existing account intact: an
     * import of a key that would widen an account succeeds in the SDK and replaces that account's
     * key, so any overlap the lookup finds refuses the import. A failed lookup fails the import
     * closed, since importing unchecked could widen an account; the caller can retry. The account
     * list compared after the import is a last guard for an account added in between.
     *
     * The import itself goes through [retryViewOnlyImport]: the engine refuses a wallet mutation
     * while it is still finishing a previous pass, for example the initial sync of an account
     * imported just before, and writes nothing when it does, so a failed import is retried quietly
     * before it is reported.
     */
    override suspend fun importViewOnlyAccount(
        synchronizer: Synchronizer,
        ufvk: String,
        name: String,
        birthday: BlockHeight?
    ): Account =
        withContext(Dispatchers.IO) {
            val overlap =
                mapViewOnlyImportFailure {
                    synchronizer.findAccountSharingKeyComponents(UnifiedFullViewingKey(ufvk))
                }
            if (overlap != null) {
                throw ViewOnlyAccountAlreadyExistsException()
            }
            val existing = synchronizer.getAccounts()
            val created =
                mapViewOnlyImportFailure {
                    retryViewOnlyImport {
                        synchronizer.importAccountByUfvk(
                            AccountImportSetup(
                                accountName = name,
                                keySource = VIEW_ONLY_KEYSOURCE,
                                ufvk = UnifiedFullViewingKey(ufvk),
                                purpose = AccountPurpose.ViewOnly,
                                birthday = birthday,
                            )
                        )
                    }
                }
            if (existing.any { it.accountUuid == created.accountUuid }) {
                throw ViewOnlyAccountAlreadyExistsException()
            }
            created
        }

    /**
     * Maps an SDK failure of the view-only import: a key collision to
     * [ViewOnlyAccountAlreadyExistsException], anything else but cancellation to
     * [ViewOnlyAccountImportException]. Neither carries the SDK's exception or message.
     */
    @Suppress("TooGenericExceptionCaught", "SwallowedException")
    private inline fun <T> mapViewOnlyImportFailure(block: () -> T): T =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: InitializeException.ImportAccountCollisionException) {
            throw ViewOnlyAccountAlreadyExistsException()
        } catch (e: Exception) {
            throw ViewOnlyAccountImportException()
        }

    override suspend fun requestNextShieldedAddress(
        requireFresh: Boolean,
        account: WalletAccount?,
        canRotate: (() -> Boolean)?,
    ): String? {
        if (canRotate?.invoke() == false) return null
        val rows = allAccounts.value
        val requestedAccount = account ?: rows?.firstOrNull { it.isSelected }
        val address = requestedAccount?.let { candidate ->
            if (canRotate == null) {
                rotateShieldedAddress(candidate, canRotate = null)
            } else {
                captureRotationSelection(candidate, rows.orEmpty(), canRotate)?.let {
                    rotateShieldedAddress(candidate, it)
                }
            }
        }
        return when {
            canRotate?.invoke() == false -> null
            address != null -> address
            requireFresh -> throw FreshShieldedAddressUnavailableException()
            else -> requestedAccount?.unifiedAddress
        }
    }

    private suspend fun captureRotationSelection(
        origin: WalletAccount,
        rows: List<WalletAccount>,
        canRotate: () -> Boolean,
    ): (() -> Boolean)? {
        val read = runCatchingRecoverable { selectedAccountUUIDProvider.captureSelection() }.getOrNull() ?: return null
        val uuid = read.uuid?.takeIf { stored -> rows.any { it.sdkAccount.accountUuid == stored } }
        return if (isSelected(origin.sdkAccount, uuid, rows.size, currentAccountList = true)) {
            { canRotate() && selectedAccountUUIDProvider.isCurrent(read) }
        } else {
            null
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun rotateShieldedAddress(account: WalletAccount, canRotate: (() -> Boolean)?): String? {
        val response = CompletableDeferred<String?>()
        log("requesting a fresh shielded address")
        return try {
            withTimeoutOrNull(ADDRESS_REQUEST_TIMEOUT) {
                val caller = currentCoroutineContext()
                val permits = { canRotate == null || (caller.isActive && canRotate()) }
                val request = AddressRequest(account.sdkAccount.accountUuid, response, permits, canRotate != null)
                requestNextShieldedAddressChannel.emit(request)
                Result.success(response.await())
            }.also {
                if (it == null) log("timed out waiting for a shielded address")
            }?.getOrNull()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("failed to receive a shielded address (${e.javaClass.simpleName})")
            null
        } finally {
            response.cancel()
        }
    }

    /**
     * The selection is cleared only once the SDK has deleted the account, so a failed deletion
     * leaves the account selected as it was, and only when the stored selection still names the
     * deleted account: [account] is a snapshot whose [WalletAccount.isSelected] can be stale, for
     * example when another account was selected while a confirmation was showing. Clearing the
     * selection or a Ledger account's stored binding both happen after the deletion has succeeded,
     * and only best-effort: the account is gone by then, so reporting a failure would tell the user to
     * retry something that cannot be retried. An orphaned binding is keyed by an account UUID that no
     * longer resolves.
     *
     * With no surviving selected UUID, the account flow falls back to the default account.
     * Clearing the deleted UUID and explicit account selections serialize so a newer selection
     * survives account removal.
     */
    @Suppress("TooGenericExceptionCaught")
    override suspend fun deleteAccountIfAuthorized(account: WalletAccount, beforeDelete: () -> Boolean): Boolean =
        withContext(Dispatchers.IO) {
            val accountUuid = account.sdkAccount.accountUuid
            try {
                // Deletion owns wallet writes. Release that guard if the current engine cannot be used.
                val synchronizer = checkNotNull(synchronizerProvider.synchronizer.value?.takeIf(::canUseEngine)) {
                    "Wallet database is temporarily unavailable"
                }
                if (!beforeDelete() || !canUseEngine(synchronizer)) return@withContext false
                val deleted = synchronizer.deleteAccount(accountUuid)
                if (!deleted) {
                    throw AccountDeletionException("Failed to delete account")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw AccountDeletionException("Failed to delete account: ${e.message}", e)
            }
            bestEffort("failed to clear the selection of a deleted account") {
                selectedAccountUUIDProvider.clearIfSelected(accountUuid)
            }
            if (account is LedgerAccount) {
                bestEffort("failed to clear the Ledger binding of a deleted account") {
                    ledgerAccountBindingProvider.clear(accountUuid)
                }
            }
            true
        }

    private fun canUseEngine(synchronizer: Synchronizer): Boolean =
        synchronizerProvider.isCurrentEngine(synchronizer) && !walletTransport.isRetired(synchronizer)

    override suspend fun renameAccountIfAuthorized(
        account: ViewOnlyAccount,
        name: String,
        walletGeneration: Long,
        permits: () -> Boolean,
    ): Boolean = withContext(Dispatchers.IO) {
        if (!permits() || !walletWriteAccess.permits(walletGeneration)) return@withContext false
        val synchronizer = walletTransport.current(synchronizerProvider) ?: return@withContext false
        val caller = currentCoroutineContext()
        walletTransport.withStableEndpoint {
            walletWriteAccess.write(walletGeneration) {
                withContext(NonCancellable) {
                    caller.ensureActive()
                    val authorized = permits() && canUseEngine(synchronizer)
                    if (authorized) synchronizer.renameAccount(account.sdkAccount.accountUuid, name)
                    authorized
                }
            }
        } ?: false
    }

    /**
     * Runs [block], logging instead of propagating its failure; cancellation still propagates.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun bestEffort(
        failureMessage: String,
        block: suspend () -> Unit
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("$failureMessage (${e.javaClass.simpleName})")
        }
    }

    private fun isKeystoneAccount(sdkAccount: Account) = sdkAccount.keySource?.lowercase() == KEYSTONE_KEYSOURCE

    private fun isLedgerAccount(sdkAccount: Account) =
        sdkAccount.keySource?.lowercase() == Account.LEDGER_KEY_SOURCE

    private fun isHWAccount(sdkAccount: Account) =
        isKeystoneAccount(sdkAccount) || isLedgerAccount(sdkAccount)

    private fun isViewOnlyAccount(sdkAccount: Account) = sdkAccount.keySource?.lowercase() == VIEW_ONLY_KEYSOURCE

    /**
     * Accounts that have no Sapling receiver of their own and are never selected by default: the
     * hardware-wallet accounts and the view-only ones.
     */
    private fun isOrchardOnlyAccount(sdkAccount: Account) = isHWAccount(sdkAccount) || isViewOnlyAccount(sdkAccount)

    /**
     * A Ledger account with no stored binding still displays and receives; it just cannot derive
     * anything, which is why its index stays null rather than being guessed as zero. A view-only
     * account is matched before the Zashi fallback, which requires an HD index and a Sapling
     * address that such an account does not have. Its name is the one stored in the wallet database,
     * else the default view-only name.
     */
    private fun createWalletAccount(
        sdkAccount: Account,
        snapshot: AccountSnapshot,
        unifiedAddress: String,
        ledgerBinding: LedgerAccountBindingData?,
    ): WalletAccount =
        when {
            isLedgerAccount(sdkAccount) -> {
                LedgerAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    orchardBalance = snapshot.balance?.orchard,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    isSelected = false,
                    deviceIdentity = ledgerBinding?.deviceIdentityEncoding,
                    zip32AccountIndex = ledgerBinding?.zip32AccountIndex,
                )
            }

            isKeystoneAccount(sdkAccount) -> {
                KeystoneAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    orchardBalance = snapshot.balance?.orchard,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    isSelected = false,
                )
            }

            isViewOnlyAccount(sdkAccount) -> {
                val customName = sdkAccount.accountName?.takeIf { it.isNotBlank() }
                ViewOnlyAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = unifiedAddress,
                    transparentAddress = snapshot.transparentAddress,
                    orchardBalance = snapshot.balance?.orchard,
                    saplingBalance = snapshot.balance?.sapling,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    isSelected = false,
                    name = customName?.let { stringRes(it) } ?: viewOnlyContent.defaultAccountName,
                    customName = customName,
                    icon = viewOnlyContent.accountIcon,
                )
            }

            else -> {
                ZodlAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    saplingAddress = snapshot.saplingAddress!!,
                    orchardBalance = snapshot.balance?.orchard,
                    saplingBalance = snapshot.balance?.sapling,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    isSelected = false,
                )
            }
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeLedgerBinding(sdkAccount: Account): Flow<LedgerAccountBindingData?> =
        if (isLedgerAccount(sdkAccount)) {
            accountPreferenceReads.flatMapLatest {
                ledgerAccountBindingProvider.observe(sdkAccount.accountUuid).recoverableReads().map { it.getOrNull() }
            }
        } else {
            flowOf(null)
        }

    /**
     * A stored UUID that names none of [allAccounts] counts as no stored UUID, so the default account
     * is selected. That heals a selection [deleteAccount] could not clear, for example when the
     * process died between the SDK deletion and the clear.
     */
    private fun publishAccountDisplay(
        snapshot: AccountRows?,
        read: SelectedAccountRead?,
    ): SelectedAccountDisplay {
        val generation = accountPreferenceReads.value
        val verified = read?.takeIf { it.generation == generation }?.result
        val storedUuid = verified?.getOrNull()
        val currentAccountList = snapshot?.generation == generation
        val rows = snapshot?.accounts
        val uuid = storedUuid?.takeIf { stored ->
            !currentAccountList || rows.orEmpty().any { it.account.accountUuid == stored }
        }
        val existingRows = accountRows.value.orEmpty()
        val publications = rows?.map { row ->
            val selected = verified?.isSuccess == true && isSelected(row.account, uuid, rows.size, currentAccountList)
            val previous = existingRows.find { it.sdkAccount.accountUuid == row.account.accountUuid }
            val address = row.snapshot.unifiedAddress.forPublication(
                previous?.unifiedAddress, currentAccountList && selected,
            )
            createWalletAccount(row.account, row.snapshot, address.value, row.ledgerBinding)
                .withSelection(selected) to address.acknowledge
        }
        val visibleRows = publications?.map { it.first }?.sortedDescending()
        val selection = when {
            verified?.isFailure == true -> SelectedAccountDisplay(AccountSelectionReadState.UNAVAILABLE, null)
            verified == null || !currentAccountList -> SelectedAccountDisplay.Checking
            else -> SelectedAccountDisplay(
                AccountSelectionReadState.VERIFIED, visibleRows?.firstOrNull { it.isSelected },
            )
        }
        // Publish the address before admitting the waiting navigation to the new destination.
        accountRows.value = visibleRows
        publications?.forEach { (_, acknowledge) -> acknowledge?.invoke() }
        return selection
    }

    private fun isSelected(sdkAccount: Account, uuid: AccountUuid?, count: Int, currentAccountList: Boolean) =
        sdkAccount.accountUuid == uuid ||
            (currentAccountList && (count == 1 || (uuid == null && !isOrchardOnlyAccount(sdkAccount))))

    @Suppress("TooGenericExceptionCaught")
    private fun observeUnifiedAddress(synchronizer: Synchronizer, sdkAccount: Account): Flow<AccountAddressUpdate> {
        suspend fun rotateAddress(): String {
            log("deriving a unified address")

            val addressRequest =
                if (isOrchardOnlyAccount(sdkAccount)) {
                    UnifiedAddressRequest.Orchard
                } else {
                    UnifiedAddressRequest.shielded
                }

            val address = synchronizer.getCustomUnifiedAddress(sdkAccount, addressRequest)

            log("derived a unified address")

            return address
        }

        return channelFlow {
            val initialAddress = rotateAddress()
            send(AccountAddressUpdate(initialAddress))

            launch {
                requestNextShieldedAddressChannel
                    .filter { it.accountUuid == sdkAccount.accountUuid }
                    .collect { original ->
                        val request = if (original.scoped) {
                            original.copy(permits = {
                                original.permits() && synchronizerProvider.isCurrentEngine(synchronizer) &&
                                    !walletTransport.isRetired(synchronizer)
                            })
                        } else {
                            original
                        }
                        val address =
                            try {
                                if (request.permits()) rotateAddress() else null
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                request.response.completeExceptionally(e)
                                if (!request.scoped) throw e
                                return@collect
                            }
                        val candidate = address?.takeIf { request.permits() }
                        when {
                            candidate == null -> request.response.complete(null)
                            request.scoped -> {
                                send(AccountAddressUpdate(candidate, initialAddress, request))
                                request.response.join()
                            }
                            else -> {
                                send(AccountAddressUpdate(candidate))
                                request.response.complete(candidate)
                            }
                        }
                    }
            }

            awaitClose()
        }.retryWhen { cause, attempt ->
            log(
                "retrying address derivation (${cause.javaClass.simpleName}), attempt $attempt"
            )
            delay(attempt.coerceAtMost(RETRY_DELAY).seconds)
            true
        }
    }

    /**
     * The account's full balance snapshot, or null while the synchronizer hasn't reported one yet
     * — see [allAccounts]'s kdoc for the null-propagation contract this feeds.
     */
    private fun observeAccountBalance(synchronizer: Synchronizer, sdkAccount: Account): Flow<AccountBalance?> =
        synchronizer.walletBalances
            .map { balances -> balances?.get(sdkAccount.accountUuid) }

    private fun observeTransparentAddress(synchronizer: Synchronizer, sdkAccount: Account): Flow<String?> =
        flow {
            emit(resolveTransparentReceiver(
                mayOmit = isViewOnlyAccount(sdkAccount),
                readAddress = { synchronizer.getTransparentAddress(sdkAccount) },
                hasTransparentReceiver = {
                    val key = requireNotNull(sdkAccount.ufvk)
                    val components = DerivationTool.getInstance().describeUnifiedFullViewingKey(
                        UnifiedFullViewingKey(key), VersionInfo.NETWORK
                    )
                    check(components != null && components.hasOrchard)
                    components.hasP2pkh
                },
            ))
        }.retryWhen { _, attempt ->
            delay(attempt.coerceAtMost(RETRY_DELAY).seconds)
            true
        }

    private fun observeSaplingAddress(synchronizer: Synchronizer, sdkAccount: Account): Flow<String?> =
        if (isOrchardOnlyAccount(sdkAccount)) {
            flowOf(null)
        } else {
            flow {
                emit(synchronizer.getSaplingAddress(sdkAccount))
            }.retryWhen { _, attempt ->
                delay(attempt.coerceAtMost(RETRY_DELAY).seconds)
                true
            }
        }
}

private data class AddressRequest(
    val accountUuid: AccountUuid,
    val response: CompletableDeferred<String?>,
    val permits: () -> Boolean,
    val scoped: Boolean,
)

private class AccountAddressUpdate(
    private val value: String,
    private val initialAddress: String = value,
    private var request: AddressRequest? = null,
) {
    private var publishedValue: String? = null

    fun forPublication(previous: String?, currentSelection: Boolean): AddressPublication {
        val pending = request ?: return AddressPublication(publishedValue ?: value)
        val accepted = currentSelection && pending.permits()
        val displayAddress = if (accepted) value else previous ?: initialAddress
        return AddressPublication(displayAddress) {
            publishedValue = displayAddress
            request = null
            pending.response.complete(value.takeIf { accepted })
        }
    }
}

private data class AddressPublication(val value: String, val acknowledge: (() -> Unit)? = null)

/**
 * Everything one account's per-field flows contribute, bundled so the Ledger binding can be combined
 * in as a further source (kotlinx's typed [combine] tops out at five).
 */
private data class SelectedAccountRead(val generation: Long, val result: Result<AccountUuid?>)

private data class AccountRowInput(
    val account: Account,
    val snapshot: AccountSnapshot,
    val ledgerBinding: LedgerAccountBindingData?,
)

private data class AccountRows(val generation: Long, val accounts: List<AccountRowInput>)

private fun WalletAccount.withSelection(selected: Boolean): WalletAccount =
    if (isSelected == selected) this else when (this) {
        is ZodlAccount -> copy(isSelected = selected)
        is KeystoneAccount -> copy(isSelected = selected)
        is LedgerAccount -> copy(isSelected = selected)
        is ViewOnlyAccount -> copy(isSelected = selected)
    }

private data class AccountSnapshot(
    val balance: AccountBalance?,
    val unifiedAddress: AccountAddressUpdate,
    val transparentAddress: String?,
    val saplingAddress: String?,
)

private const val RETRY_DELAY = 3L

/** Omit only a receiver the SDK confirms the view-only key does not contain. */
// The public SDK has no typed missing-receiver exception; confirm the key components before omitting it.
@Suppress("TooGenericExceptionCaught")
internal suspend fun resolveTransparentReceiver(
    mayOmit: Boolean,
    readAddress: suspend () -> String,
    hasTransparentReceiver: suspend () -> Boolean,
): String? = try {
    readAddress()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (failure: Exception) {
    if (mayOmit && !hasTransparentReceiver()) null else throw failure
}

/**
 * Bounds both submission to the rotation collector and delivery of the address. Receive can
 * use the current address on timeout. A swap that requires a new address must get one first.
 */
private val ADDRESS_REQUEST_TIMEOUT = 15.seconds

private const val KEYSTONE_KEYSOURCE = "keystone"

/**
 * The key source a view-only import is stored with, which is how the account is recognised again.
 */
internal const val VIEW_ONLY_KEYSOURCE = "view_only"

/**
 * How many times [retryViewOnlyImport] tries the SDK's view-only import before it gives up.
 */
private const val VIEW_ONLY_IMPORT_ATTEMPTS = 3

/**
 * The wait before the first retry of [retryViewOnlyImport], in milliseconds; it doubles before
 * every further retry.
 */
private const val VIEW_ONLY_IMPORT_FIRST_RETRY_DELAY_MS = 2_000L

/**
 * Runs [attempt], the SDK's view-only import, up to [VIEW_ONLY_IMPORT_ATTEMPTS] times with a
 * doubling wait in between, and rethrows the last failure. The engine refuses a wallet mutation
 * while it is still finishing a previous pass and writes nothing when it does, so a later attempt
 * can succeed. Cancellation and a key collision are rethrown at once: neither changes on a retry.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException")
internal suspend fun <T> retryViewOnlyImport(attempt: suspend () -> T): T {
    var retryDelay = VIEW_ONLY_IMPORT_FIRST_RETRY_DELAY_MS
    repeat(VIEW_ONLY_IMPORT_ATTEMPTS - 1) {
        try {
            return attempt()
        } catch (e: CancellationException) {
            throw e
        } catch (e: InitializeException.ImportAccountCollisionException) {
            throw e
        } catch (e: Exception) {
            delay(retryDelay)
            retryDelay *= 2
        }
    }
    return attempt()
}

class AccountDeletionException(
    message: String,
    cause: Throwable? = null
) : Exception(message, cause)

class FreshShieldedAddressUnavailableException :
    IllegalStateException("A fresh shielded address is unavailable. Wait for wallet synchronization and retry.")
