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
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import cash.z.ecc.android.sdk.tool.DerivationTool
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AccountEdit
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccountBindingData
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountAlreadyExistsException
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccountImportException
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.checkAccountEdit
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.LedgerAccountBindingProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SelectedAccountUUIDProvider
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.retainWhileWalletExists
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.combineToFlow
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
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
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.scan
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Suppress("TooManyFunctions")
interface AccountDataSource {
    val allAccounts: StateFlow<List<WalletAccount>?>
    val membership: StateFlow<AccountMembership?>

    /** Includes every registered name even while individual addresses are being derived. */
    val registeredNames: Flow<Map<String, StringResource>>

    /** Wait for every receiver when planning across accounts. */
    val completeAccounts: Flow<List<WalletAccount>?> get() = allAccounts

    /** Wait for this route's account or confirmed removal, independently of other receivers. */
    fun resolvedRows(keyId: String): Flow<List<WalletAccount>> = completeAccounts.filterNotNull()

    val selectedAccount: Flow<WalletAccount?>

    val zashiAccount: Flow<ZodlAccount?>

    suspend fun getAllAccounts(): List<WalletAccount>

    suspend fun getLedgerAccounts(): List<LedgerAccount> = getAllAccounts().filterIsInstance<LedgerAccount>()

    suspend fun getSelectedAccount(): WalletAccount

    suspend fun getZashiAccount(): ZodlAccount

    val selectionRevision: Long get() = 0
    val selectionChecks: Flow<Unit> get() = flowOf(Unit)

    suspend fun isCommittedSelection(account: WalletAccount): Boolean

    suspend fun confirmSelection(account: WalletAccount): ConfirmedAccountSelection? = null

    suspend fun selectAccount(account: Account)

    suspend fun selectImportedAccount(account: Account, ownsImport: () -> Boolean): Boolean = false

    suspend fun selectAccount(account: WalletAccount)

    suspend fun selectAccountIfAllowed(
        account: WalletAccount,
        generation: Long,
        canCommit: () -> Boolean,
    ): Long? = null

    suspend fun importKeystoneAccount(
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
        ufvk: String,
        name: String,
        birthday: BlockHeight? = null
    ): Account

    suspend fun requestNextShieldedAddress(requireFresh: Boolean = false): String

    suspend fun deleteAccount(account: WalletAccount)

    /**
     * Stores [name] as the name of the view-only [account] in the wallet database, from where
     * [allAccounts] picks it up. Hardware-wallet and Zodl accounts are never renamed.
     *
     * @throws cash.z.ecc.android.sdk.exception.InitializeException.RenameAccountException if the SDK
     *         could not store the name.
     */
    suspend fun renameAccount(
        account: ViewOnlyAccount,
        name: String
    )
}

class ConfirmedAccountSelection internal constructor(private val remainsCurrent: () -> Boolean) {
    fun canOperate(): Boolean = remainsCurrent()
}

@Suppress("TooManyFunctions")
class AccountDataSourceImpl(
    private val synchronizerProvider: SynchronizerProvider,
    private val selectedAccountUUIDProvider: SelectedAccountUUIDProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val ledgerAccountBindingProvider: LedgerAccountBindingProvider,
    private val viewOnlyContent: ViewOnlyContent,
    private val context: Context,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) : AccountDataSource {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val accountImportMutex = Mutex()
    private val rotationMutex = Mutex()
    private val requestNextShieldedAddressChannel = MutableSharedFlow<AddressRequest>()

    /**
     * A null balances snapshot from the synchronizer propagates as null all the way through each
     * account's balance fields (never suppressed, never defaulted to zero) — a fresh wallet's
     * accounts are visible immediately, with their balances arriving once the synchronizer reports
     * them. Zero is only ever a real reported value, never a stand-in for "not loaded yet".
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val accountRows: StateFlow<AccountRows?> =
        synchronizerProvider
            .synchronizer
            .flatMapLatest { synchronizer ->
                synchronizer
                    ?.accountsFlow
                    ?.filterNotNull()
                    ?.flatMapLatest accounts@{ sdkAccounts ->
                        if (sdkAccounts.isEmpty()) return@accounts flowOf(AccountRows(emptyList(), null, emptyList()))
                        sdkAccounts.map { account ->
                            val loading: Flow<AccountSnapshot?> = observeAccount(synchronizer, account)
                            loading.onStart { emit(null) }
                        }.combineToFlow()
                            .combine(selectedAccountUUIDProvider.uuid) { rows, saved ->
                                AccountRows(sdkAccounts, selectedId(sdkAccounts, saved), rows.filterNotNull())
                            }
                    }
                    ?: flowOf(null)
            }.retainWhileWalletExists(persistableWalletProvider)
            .scan(null as AccountRows?) { previous, current -> current?.retainMembers(previous) }
            .stateIn(
                scope = scope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    override val allAccounts =
        accountRows.map { it?.availableAccounts() }.stateIn(scope, SharingStarted.Eagerly, null)

    override val membership = accountRows.map { snapshot ->
        snapshot?.members?.let { members ->
            AccountMembership(
                members.map { it.accountUuid },
                members.none(::isKeystoneAccount),
                members.none(::isLedgerAccount),
                members.filterNot(::isViewOnlyAccount).map { it.accountUuid },
            )
        }
    }.stateIn(scope, SharingStarted.Eagerly, null)

    override val registeredNames =
        accountRows.filterNotNull().map { rows ->
            rows.members.associate { it.accountUuid.toStorageKeyId() to displayName(it) }
        }.distinctUntilChanged()

    private fun displayName(account: Account): StringResource =
        when {
            isLedgerAccount(account) -> stringRes(R.string.accounts_ledger)
            isKeystoneAccount(account) -> stringRes(R.string.accounts_keystone)
            isViewOnlyAccount(account) -> account.customViewOnlyName()?.let { stringRes(it) }
                ?: viewOnlyContent.defaultAccountName
            else -> stringRes(R.string.accounts_zashi)
        }

    private fun Account.customViewOnlyName() = accountName?.takeIf { it.isNotBlank() }

    override val completeAccounts =
        accountRows.map { rows -> rows?.takeIf { it.isComplete }?.availableAccounts() }

    override fun resolvedRows(keyId: String): Flow<List<WalletAccount>> =
        accountRows.filterNotNull().mapNotNull { snapshot ->
            val owner = snapshot.members.firstOrNull { it.accountUuid.toStorageKeyId() == keyId }
            when {
                owner == null -> emptyList()
                snapshot.rows.none { it.account.accountUuid == owner.accountUuid } -> null
                else -> snapshot.availableAccounts()
            }
        }

    private fun AccountRows.availableAccounts(): List<WalletAccount>? =
        rows.takeUnless { it.isEmpty() && members.isNotEmpty() }
            ?.map { createWalletAccount(it, it.account.accountUuid == selected) }
            ?.sortedDescending()

    override val selectedAccount: Flow<WalletAccount?> =
        allAccounts
            .map { account ->
                account?.firstOrNull { it.isSelected }
            }.distinctUntilChanged()

    override val zashiAccount: Flow<ZodlAccount?> =
        allAccounts
            .map { account ->
                account?.filterIsInstance<ZodlAccount>()?.firstOrNull()
            }.distinctUntilChanged()

    override suspend fun getAllAccounts() = withContext(Dispatchers.IO) { completeAccounts.filterNotNull().first() }

    override suspend fun getLedgerAccounts(): List<LedgerAccount> =
        accountRows.filterNotNull().mapNotNull { snapshot ->
            // Pairing needs every registered Ledger for duplicate and repair checks, but no other receiver.
            val registered = snapshot.members.count(::isLedgerAccount)
            snapshot.rows.filter { isLedgerAccount(it.account) }
                .takeIf { it.size == registered }
                ?.map { createWalletAccount(it, it.account.accountUuid == snapshot.selected) as LedgerAccount }
        }.first()

    override suspend fun getSelectedAccount() = withContext(Dispatchers.IO) { selectedAccount.filterNotNull().first() }

    override suspend fun getZashiAccount() = withContext(Dispatchers.IO) { zashiAccount.filterNotNull().first() }

    override val selectionRevision get() = selectedAccountUUIDProvider.revision

    override val selectionChecks: Flow<Unit>
        get() = combine(synchronizerProvider.synchronizer, selectedAccountUUIDProvider.revisions) { _, _ -> }

    override suspend fun isCommittedSelection(account: WalletAccount): Boolean =
        runCatchingRecoverable { confirmSelection(account) }.getOrNull() != null

    override suspend fun confirmSelection(account: WalletAccount): ConfirmedAccountSelection? =
        withContext(Dispatchers.IO) {
            val engine = synchronizerProvider.synchronizer.value ?: return@withContext null
            val revision = selectionRevision
            val id = account.sdkAccount.accountUuid
            val current = ConfirmedAccountSelection {
                !selectedAccountUUIDProvider.selectionWritePending && selectionRevision == revision &&
                    synchronizerProvider.isCurrentSynchronizer(engine) &&
                    allAccounts.value?.singleOrNull { it.isSelected }?.sdkAccount?.accountUuid == id
            }
            if (!current.canOperate()) return@withContext null
            // UI rows can still omit a newly imported, already selected account.
            val accounts = engine.getAccounts()
            val committed = selectedId(accounts, selectedAccountUUIDProvider.getUUID())
            current.takeIf { committed == id && it.canOperate() }
        }

    // An SDK import can finish before allAccounts emits the new row.
    override suspend fun selectImportedAccount(account: Account, ownsImport: () -> Boolean): Boolean {
        val generation = walletWriteAccess.token()
        return walletWriteAccess.write(generation) {
            selectedAccountUUIDProvider.setUUIDIfAllowed(account.accountUuid) {
                walletWriteAccess.permits(generation) && ownsImport()
            }
        } != null
    }

    override suspend fun selectAccount(account: Account) {
        val version = walletWriteAccess.token()
        withContext(Dispatchers.IO) {
            walletWriteAccess.write(version) { selectedAccountUUIDProvider.setUUID(account.accountUuid) }
        }
    }

    override suspend fun selectAccount(account: WalletAccount) = selectAccount(account.sdkAccount)

    override suspend fun selectAccountIfAllowed(
        account: WalletAccount,
        generation: Long,
        canCommit: () -> Boolean,
    ): Long? =
        withContext(Dispatchers.IO) {
            val uuid = account.sdkAccount.accountUuid
            walletWriteAccess.write(generation) {
                selectedAccountUUIDProvider.setUUIDIfAllowed(uuid) {
                    walletWriteAccess.permits(generation) && canCommit() &&
                        allAccounts.value?.any { it.sdkAccount.accountUuid == uuid } == true
                }
            }
        }

    private suspend fun importHardware(
        matchesVendor: (Account) -> Boolean,
        setup: () -> AccountImportSetup,
        bind: suspend (Synchronizer, Account) -> Unit = { _, _ -> },
    ): Account = withContext(Dispatchers.IO) {
        accountImportMutex.withLock {
            val engine = synchronizerProvider.getSynchronizer()
            val existing = engine.getAccounts()
            check(existing.none(matchesVendor)) { "Hardware wallet already connected" }
            // Import can widen an existing account in place, even for a spending key.
            val request = setup()
            if (engine.findAccountSharingKeyComponents(request.ufvk) != null) {
                throw InitializeException.ImportAccountCollisionException(null)
            }
            val created = engine.importAccountByUfvk(request)
            if (existing.any { it.accountUuid == created.accountUuid }) {
                throw InitializeException.ImportAccountCollisionException(null)
            }
            bind(engine, created)
            created
        }
    }

    @OptIn(ExperimentalStdlibApi::class)
    override suspend fun importKeystoneAccount(
        ufvk: String,
        seedFingerprint: String,
        index: Long,
        birthday: BlockHeight?
    ): Account =
        importHardware(::isKeystoneAccount, setup = {
            AccountImportSetup(
                accountName = context.getString(R.string.accounts_keystone),
                keySource = KEYSTONE_KEYSOURCE,
                ufvk = UnifiedFullViewingKey(ufvk),
                purpose = AccountPurpose.Spending(
                    seedFingerprint = seedFingerprint.hexToByteArray(),
                    zip32AccountIndex = Zip32AccountIndex.new(index)
                ),
                birthday = birthday,
            )
        })

    /**
     * A Ledger account with no binding can never sign, so the import and the binding write are
     * all-or-nothing: if the binding cannot be stored, the just-imported account is deleted again
     * before the failure propagates, cancellation included, so the rollback runs non-cancellable.
     * It is best-effort — a failure to undo must not replace the exception that says what actually
     * went wrong.
     */
    @Suppress("TooGenericExceptionCaught")
    override suspend fun importLedgerAccount(
        pairing: LedgerAccountPairing,
        birthday: BlockHeight?
    ): Account =
        importHardware(::isLedgerAccount, setup = {
            pairing.accountImportSetup(
                accountName = context.getString(R.string.accounts_ledger),
                birthday = birthday,
            )
        }) { synchronizer, created ->
            try {
                ledgerAccountBindingProvider.save(
                    accountUuid = created.accountUuid,
                    deviceIdentityEncoding = pairing.binding.deviceIdentity.encoding,
                    zip32AccountIndex = pairing.binding.zip32AccountIndex.index,
                )
            } catch (e: Exception) {
                withContext(NonCancellable) {
                    runCatching { synchronizer.deleteAccount(created.accountUuid) }
                        .onFailure { Twig.warn { "Failed to roll back the Ledger account import" } }
                }
                throw e
            }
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
        ufvk: String,
        name: String,
        birthday: BlockHeight?
    ): Account =
        withContext(Dispatchers.IO) {
            accountImportMutex.withLock {
                val synchronizer = synchronizerProvider.getSynchronizer()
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

    override suspend fun requestNextShieldedAddress(requireFresh: Boolean): String {
        val owner = currentCoroutineContext()[PaymentDraftOwner]
        owner?.requireCurrent()
        val engine = synchronizerProvider.synchronizer.value
            ?.takeIf { synchronizerProvider.isCurrentSynchronizer(it) }
            ?: throw CancellationException("Wallet reconnecting")
        val revision = selectionRevision
        val account = owner?.account ?: withTimeoutOrNull(ADDRESS_REQUEST_TIMEOUT) {
            selectedAccount.filterNotNull().first()
        } ?: throw CancellationException("Account unavailable")
        val id = account.sdkAccount.accountUuid
        fun current() = revision == selectionRevision &&
            engine === synchronizerProvider.synchronizer.value && synchronizerProvider.isCurrentSynchronizer(engine) &&
            allAccounts.value?.firstOrNull { it.isSelected }?.sdkAccount?.accountUuid == id &&
            owner?.permits() != false

        if (!current()) throw CancellationException("Account changed before address request")
        val result = rotateShieldedAddress(id, engine, requireFresh, ::current)
        if (!current()) throw CancellationException("Account changed during address request")
        // Receive can offer the existing address with a warning. A quote must never use that fallback.
        return result?.takeUnless { it == account.unifiedAddress } ?: throw FreshShieldedAddressUnavailableException()
    }

    private suspend fun rotateShieldedAddress(
        id: AccountUuid,
        engine: Synchronizer,
        requireFresh: Boolean,
        current: () -> Boolean,
    ): String? {
        // A previous SDK call can still occupy the collector. Bound delivery as well as the reply.
        return withTimeoutOrNull(ADDRESS_REQUEST_TIMEOUT) {
            rotationMutex.withLock {
                if (!current()) return@withLock null
                val reply = CompletableDeferred<String?>()
                try {
                    requestNextShieldedAddressChannel.emit(AddressRequest(id, engine, reply, current))
                    val rotated = reply.await()
                    // A quote consumes the reply directly. Receive and Request read the published
                    // account. Keep later rotations queued until this exact address is visible.
                    if (!requireFresh && rotated != null) {
                        selectedAccount.first { !current() || it?.unifiedAddress == rotated }
                    }
                    rotated
                } finally {
                    reply.cancel()
                }
            }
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
     * A cleared or missing UUID selects the default account. Callers must leave any newer
     * selection intact. A failed SDK deletion leaves the stored selection untouched.
     */
    @Suppress("TooGenericExceptionCaught")
    override suspend fun deleteAccount(account: WalletAccount) =
        withContext(Dispatchers.IO) {
            val accountUuid = account.sdkAccount.accountUuid
            try {
                // Never wait for a replacement wallet inside the admitted removal.
                val synchronizer = checkNotNull(synchronizerProvider.synchronizer.value)
                check(synchronizer.getAccounts().any { it.accountUuid == accountUuid })
                check(synchronizerProvider.isCurrentSynchronizer(synchronizer))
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
        }

    override suspend fun renameAccount(
        account: ViewOnlyAccount,
        name: String
    ) = withContext(Dispatchers.IO) {
        val version = coroutineContext[AccountEdit]?.version ?: walletWriteAccess.token()
        account.checkAccountEdit()
        val engine = synchronizerProvider.getSynchronizer()
        walletWriteAccess.write(version) {
            account.checkAccountEdit()
            engine.renameAccount(account.sdkAccount.accountUuid, name)
        } ?: throw CancellationException("Wallet replaced before account edit")
        Unit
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
        } catch (_: Exception) {
            Twig.warn { failureMessage }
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
    private fun createWalletAccount(snapshot: AccountSnapshot, isSelected: Boolean): WalletAccount {
        val sdkAccount = snapshot.account
        return when {
            isLedgerAccount(sdkAccount) -> {
                LedgerAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = snapshot.unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    orchardBalance = snapshot.balance?.orchard,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    transparentLocked = snapshot.balance?.unshieldedLocked,
                    pqBalance = snapshot.balance?.tpq,
                    isSelected = isSelected,
                    deviceIdentity = snapshot.ledgerBinding?.deviceIdentityEncoding,
                    zip32AccountIndex = snapshot.ledgerBinding?.zip32AccountIndex,
                )
            }

            isKeystoneAccount(sdkAccount) -> {
                KeystoneAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = snapshot.unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    orchardBalance = snapshot.balance?.orchard,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    transparentLocked = snapshot.balance?.unshieldedLocked,
                    pqBalance = snapshot.balance?.tpq,
                    isSelected = isSelected,
                )
            }

            isViewOnlyAccount(sdkAccount) -> {
                ViewOnlyAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = snapshot.unifiedAddress,
                    transparentAddress = snapshot.transparentAddress,
                    orchardBalance = snapshot.balance?.orchard,
                    saplingBalance = snapshot.balance?.sapling,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    transparentLocked = snapshot.balance?.unshieldedLocked,
                    pqBalance = snapshot.balance?.tpq,
                    isSelected = isSelected,
                    name = displayName(sdkAccount),
                    customName = sdkAccount.customViewOnlyName(),
                    icon = viewOnlyContent.accountIcon,
                )
            }

            else -> {
                ZodlAccount(
                    sdkAccount = sdkAccount,
                    unifiedAddress = snapshot.unifiedAddress,
                    transparentAddress = requireNotNull(snapshot.transparentAddress),
                    saplingAddress = snapshot.saplingAddress!!,
                    supportsPq = snapshot.supportsPq,
                    orchardBalance = snapshot.balance?.orchard,
                    saplingBalance = snapshot.balance?.sapling,
                    ironwoodBalance = snapshot.balance?.ironwood,
                    transparentBalance = snapshot.balance?.unshielded,
                    transparentLocked = snapshot.balance?.unshieldedLocked,
                    pqBalance = snapshot.balance?.tpq,
                    isSelected = isSelected,
                )
            }
        }
    }

    private fun observeLedgerBinding(sdkAccount: Account): Flow<LedgerAccountBindingData?> =
        if (isLedgerAccount(sdkAccount)) {
            ledgerAccountBindingProvider.observe(sdkAccount.accountUuid)
        } else {
            flowOf(null)
        }

    // Recover a deleted selection using the software wallet, or the only remaining account.
    private fun selectedId(accounts: List<Account>, saved: AccountUuid?): AccountUuid? =
        accounts.firstOrNull { it.accountUuid == saved }?.accountUuid
            ?: accounts.singleOrNull()?.accountUuid
            ?: accounts.firstOrNull { !isOrchardOnlyAccount(it) }?.accountUuid

    private fun observeAccount(synchronizer: Synchronizer, account: Account): Flow<AccountSnapshot> =
        combine(
            observeAccountBalance(synchronizer, account),
            observeUnifiedAddress(synchronizer, account),
            observeTransparentAddress(synchronizer, account),
            observeSaplingAddress(synchronizer, account),
            observeLedgerBinding(account),
        ) { balance, unified, transparent, sapling, binding ->
            AccountSnapshot(
                account = account,
                balance = balance,
                supportsPq = (balance?.tpq?.spendable?.value ?: 0L) > 0L && synchronizer.supportsTPQSpending,
                unifiedAddress = unified,
                transparentAddress = transparent,
                saplingAddress = sapling,
                ledgerBinding = binding,
            )
        }

    @Suppress("TooGenericExceptionCaught")
    private fun observeUnifiedAddress(synchronizer: Synchronizer, sdkAccount: Account): Flow<String> {
        // ZIP 219 discourages new Sapling receivers. Legacy Sapling access is derived separately.
        suspend fun rotateAddress() =
            synchronizer.getCustomUnifiedAddress(sdkAccount, UnifiedAddressRequest.Orchard)

        return channelFlow {
            // Publish only after the replay-free rotation channel has registered this account.
            var latest = rotateAddress()
            requestNextShieldedAddressChannel
                .onSubscription {
                    if (synchronizerProvider.isCurrentSynchronizer(synchronizer)) send(latest)
                }
                .filter { it.engine === synchronizer && it.accountUuid == sdkAccount.accountUuid }
                .collect {
                    if (!it.reply.isActive || !it.current()) {
                        it.reply.complete(null)
                        return@collect
                    }
                    val address =
                        try {
                            rotateAddress()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            it.reply.complete(null)
                            throw e
                        }
                    // Queued callers may still hold an account snapshot from before the last rotation.
                    val result = address.takeIf { next -> next != latest && it.reply.isActive && it.current() }
                    if (result != null) {
                        latest = result
                        send(result)
                    }
                    it.reply.complete(result)
                }
        }.retryWhen { _, attempt ->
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
    val engine: Synchronizer,
    val reply: CompletableDeferred<String?>,
    val current: () -> Boolean,
)

// Publish removals and selection changes even if deriving a remaining receiver stalls.
// An empty SDK roster is authoritative. An empty snapshot for a nonempty roster means loading.
private data class AccountRows(
    val members: List<Account>,
    val selected: AccountUuid?,
    val rows: List<AccountSnapshot>,
) {
    fun retainMembers(previous: AccountRows?): AccountRows {
        if (isComplete || previous == null) return this
        val missing = members.associateByTo(mutableMapOf()) { it.accountUuid }
        rows.forEach { missing.remove(it.account.accountUuid) }
        val retained = previous.rows.mapNotNull { row ->
            val current = missing[row.account.accountUuid] ?: return@mapNotNull null
            // A rename updates the roster before the address refresh. Keep the address, not the old label.
            if (row.account.keySource != current.keySource) return@mapNotNull null
            row.copy(account = current)
        }
        return copy(rows = rows + retained)
    }

    val isComplete: Boolean get() = rows.size == members.size
}

private data class AccountSnapshot(
    val account: Account,
    val balance: AccountBalance?,
    val supportsPq: Boolean,
    val unifiedAddress: String,
    val transparentAddress: String?,
    val saplingAddress: String?,
    val ledgerBinding: LedgerAccountBindingData?,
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
 * Upper bound on how long [AccountDataSourceImpl.requestNextShieldedAddress] waits for
 * [AccountDataSourceImpl.observeUnifiedAddress]'s collector to deliver a rotated address. The
 * collector can be unsubscribed during a [kotlinx.coroutines.flow.retryWhen] backoff, so an
 * unbounded wait can hang indefinitely. This also bounds publication to Receive and Request.
 * Only those screens can fall back to the current address. Quotes require fresh success.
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
