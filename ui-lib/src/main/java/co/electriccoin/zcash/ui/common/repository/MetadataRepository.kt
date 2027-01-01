package co.electriccoin.zcash.ui.common.repository

import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.datasource.SwapReportReferences
import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MetadataDataSource
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.model.metadata.ApprovedSwapAsset
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.provider.MetadataKeyStorageProvider
import co.electriccoin.zcash.ui.common.provider.PersistableWalletProvider
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.serialization.metadata.MetadataKey
import co.electriccoin.zcash.ui.design.util.combineToFlow
import kotlinx.coroutines.CoroutineScope
import co.electriccoin.zcash.ui.common.model.AccountEdit
import co.electriccoin.zcash.ui.common.model.checkAccountEdit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.math.BigDecimal
import java.time.Instant

@Suppress("TooManyFunctions")
interface MetadataRepository {
    /**
     * Every account's metadata by its UUID, each read under the account's own key; empty at first,
     * an account missing until its metadata is read. Shared by all collectors, and the accounts are
     * subscribed to again only when their set changes, each keeping its entry while it is read again.
     */
    val metadata: StateFlow<Map<AccountUuid, MetadataV3>>

    /**
     * Returns whether the change was saved. The write finishes in the repository's own scope even
     * when the caller is cancelled, and a false result has already been logged.
     */
    suspend fun setTxBookmark(txId: String, owner: TransactionNoteOwner, bookmarked: Boolean): Boolean

    /**
     * Returns whether the note was saved; see [setTxBookmark].
     */
    suspend fun createOrUpdateTxNote(
        txId: String,
        note: String,
        accountUuid: AccountUuid,
        token: Long,
        expected: String?,
    ): Boolean

    /**
     * Returns whether the note was deleted; see [setTxBookmark].
     */
    suspend fun deleteTxNote(txId: String, accountUuid: AccountUuid, token: Long, expected: String?): Boolean

    suspend fun readTxNote(txId: String, accountUuid: AccountUuid, token: Long): String?

    /**
     * A background write: a failure is only logged.
     */
    suspend fun markTxMemoAsRead(txId: String, owner: TransactionNoteOwner): Boolean

    suspend fun trackIncoming(result: SwapQuoteData.Success): Boolean

    suspend fun reserveSwapFunding(approval: SwapFundingReservation): Boolean

    suspend fun markSwapFundingNotSubmitted(approval: SwapFundingReservation): Boolean

    suspend fun trackedSwap(depositAddress: String): TrackedSwap?

    suspend fun updateSwap(tracked: TrackedSwap, result: SwapQuoteStatus)

    fun observeTransactionMetadata(transaction: Transaction): Flow<TransactionMetadata>

    fun observeActivityMetadata(): Flow<ActivityMetadata?>

    fun observeLastUsedAssetHistory(): Flow<Set<SimpleSwapAsset>?>

    /** [accountUuid]'s icon colour from [metadata], null while unread or when it has none. */
    fun observeColor(accountUuid: AccountUuid): Flow<Color?>

    /** Stores [color] as [account]'s icon colour and returns whether it was saved; see [setTxBookmark]. */
    suspend fun setAccountColor(account: WalletAccount, color: Color): Boolean

    suspend fun delete()
}

@Suppress("TooManyFunctions")
class MetadataRepositoryImpl(
    private val accountDataSource: AccountDataSource,
    private val metadataDataSource: MetadataDataSource,
    private val metadataKeyStorageProvider: MetadataKeyStorageProvider,
    private val persistableWalletProvider: PersistableWalletProvider,
    private val simpleSwapAssetProvider: SimpleSwapAssetProvider,
    private val walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
) : MetadataRepository {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val mutex = Mutex()
    private val settlements = SwapSettlements()

    private val keyMutex = Mutex()
    private val retryReads = MutableSharedFlow<AccountUuid>()
    private val failedReads = MutableStateFlow(emptySet<TransactionNoteOwner>())

    @OptIn(ExperimentalCoroutinesApi::class)
    override val metadata: StateFlow<Map<AccountUuid, MetadataV3>> =
        accountDataSource.allAccounts
            .filterNotNull()
            .distinctUntilChangedBy { accounts -> accounts.map { it.sdkAccount.accountUuid } }
            .combine(walletWriteAccess.version) { accounts, version -> accounts to version }
            .flatMapLatest { (accounts, version) ->
                if (!walletWriteAccess.permits(version)) return@flatMapLatest flowOf(emptyMap())
                val previous = metadata.value
                accounts
                    .map { account ->
                        val uuid = account.sdkAccount.accountUuid
                        observeMetadata(account, initial = previous[uuid], version = version).map { uuid to it }
                    }.combineToFlow()
                    .map { entries -> entries.mapNotNull { (uuid, content) -> content?.let { uuid to it } }.toMap() }
            }.stateIn(
                scope = scope,
                started = SharingStarted.WhileSubscribed(0, 0),
                initialValue = emptyMap()
            )

    /** The selected account's entry in [metadata]. */
    private val selectedSnapshot =
        combine(
            accountDataSource.selectedAccount.map { it?.sdkAccount?.accountUuid }.distinctUntilChanged(),
            metadata
        ) { uuid, all ->
            uuid?.let { id -> id to all[id] }
        }.distinctUntilChanged()

    private val selectedMetadata = selectedSnapshot.map { it?.second }

    override suspend fun setTxBookmark(txId: String, owner: TransactionNoteOwner, bookmarked: Boolean) =
        writeTransactionMetadata(owner.accountUuid, owner.token) {
            metadataDataSource.setTxBookmarked(txId, it, bookmarked)
        }

    override suspend fun createOrUpdateTxNote(
        txId: String,
        note: String,
        accountUuid: AccountUuid,
        token: Long,
        expected: String?,
    ) =
        writeTransactionMetadata(accountUuid, token) { metadataDataSource.replaceTxNote(txId, it, expected, note) }

    override suspend fun deleteTxNote(txId: String, accountUuid: AccountUuid, token: Long, expected: String?) =
        writeTransactionMetadata(accountUuid, token) { metadataDataSource.replaceTxNote(txId, it, expected, null) }

    override suspend fun readTxNote(txId: String, accountUuid: AccountUuid, token: Long): String? {
        requireCurrentNoteSession(token)
        val account = checkNotNull(noteAccount(accountUuid)) { "Transaction account is unavailable" }
        val key = getMetadataKey(account, token)
        requireCurrentNoteSession(token)
        checkNotNull(key) { "Transaction metadata is unavailable" }
        val read = walletWriteAccess.write(token) {
            mutex.withLock {
                check(noteAccount(accountUuid) != null && walletWriteAccess.permits(token))
                NoteRead(metadataDataSource.readTxNote(txId, key))
            }
        }
        requireCurrentNoteSession(token)
        return checkNotNull(read) { "Transaction metadata is unavailable" }.note
    }

    private fun requireCurrentNoteSession(token: Long) {
        if (token != walletWriteAccess.token()) throw TransactionNoteSessionExpiredException()
    }

    private suspend fun writeTransactionMetadata(
        accountUuid: AccountUuid,
        token: Long,
        operation: suspend (MetadataKey) -> Boolean,
    ): Boolean {
        val account = noteAccount(accountUuid) ?: return false
        return updateMetadataAndAwait(account, token) { key ->
            noteAccount(accountUuid) != null && operation(key)
        }
    }

    private fun noteAccount(accountUuid: AccountUuid) =
        accountDataSource.allAccounts.value?.firstOrNull { it.sdkAccount.accountUuid == accountUuid }

    private data class NoteRead(val note: String?)

    override suspend fun markTxMemoAsRead(txId: String, owner: TransactionNoteOwner) =
        writeTransactionMetadata(owner.accountUuid, owner.token) {
            metadataDataSource.markTxMemoAsRead(txId = txId, key = it)
        }

    override suspend fun trackIncoming(result: SwapQuoteData.Success): Boolean {
        val owner = result.incoming ?: return false
        val version = walletWriteAccess.token()
        val quote = result.quote
        return owner.permits() && quote.mode == SwapMode.FLEX_INPUT && updateMetadataLocked(version, owner.account) {
            owner.permits() && metadataDataSource.reserveSwap(quote.pendingSwap(), it)
        }
    }

    override suspend fun reserveSwapFunding(approval: SwapFundingReservation): Boolean =
        updateMetadataLocked(approval.version, approval.account) { key ->
            val quote = approval.proposal.quote
            quote.mode != SwapMode.FLEX_INPUT && metadataDataSource.reserveSwap(quote.pendingSwap(approval), key)
        }

    private fun SwapQuote.pendingSwap(approval: SwapFundingReservation? = null): SwapMetadataV3 {
        val proposal = approval?.proposal
        val incoming = takeIf { mode == SwapMode.FLEX_INPUT }
        return SwapMetadataV3(
            depositAddress = if (proposal == null) depositAddress.address else proposal.destination.address,
            provider = provider,
            lastUpdated = Instant.now(),
            fromAsset = originAsset.metadataAsset(),
            approvedOrigin = originAsset.approvedIdentity(),
            approvedDestination = destinationAsset.approvedIdentity(),
            toAsset = destinationAsset.metadataAsset(),
            totalFees = proposal?.totalFees ?: Zatoshi(0),
            totalUSDFeesInternal = proposal?.totalFeesUsd ?: BigDecimal.ZERO,
            exactInput = mode == SwapMode.EXACT_INPUT,
            amountOutFormatted = amountOutFormatted,
            status = SwapStatus.PENDING,
            fundingReservation = approval?.id,
            approvedRecipientHash = paymentRecipientHash(destinationAddress.address),
            approvedOutput = if (mode == SwapMode.EXACT_OUTPUT) amountOutFormatted else checkNotNull(minimumAmountOut),
            originalDepositDeadlineMillis = incoming?.deadline?.toEpochMilliseconds(),
            originalMinimumDeposit = incoming?.minimumAmountIn,
            approvedRefundHash = incoming?.let { paymentRecipientHash(it.refundAddress.address) },
        )
    }

    private fun SwapAsset.approvedIdentity() = ApprovedSwapAsset(assetId, decimals, contractAddress)

    private fun SwapAsset.metadataAsset(): MetadataSimpleSwapAssetV3 {
        val asset = simpleSwapAssetProvider.get(tokenTicker, chainTicker)
        return MetadataSimpleSwapAssetV3(asset.tokenTicker, asset.chainTicker)
    }

    override suspend fun markSwapFundingNotSubmitted(approval: SwapFundingReservation): Boolean =
        updateMetadataLocked(approval.version, approval.account) { key ->
            metadataDataSource.markSwapFundingNotSubmitted(approval.proposal.destination.address, approval.id, key)
        }

    override suspend fun trackedSwap(depositAddress: String): TrackedSwap? {
        val account = accountDataSource.selectedAccount.filterNotNull().first()
        val id = account.sdkAccount.accountUuid
        val version = walletWriteAccess.token()
        // Missing ownership ends polling. A failed read must reach the caller's retry policy.
        val owner = accountDataSource.confirmSelection(account) ?: return null
        val current = { walletWriteAccess.permits(version) && owner.canOperate() }
        val ownershipChecks = combine(
            accountDataSource.selectionChecks,
            accountDataSource.allAccounts,
            walletWriteAccess.admissionChanges,
        ) { _, _, _ -> Unit }
        // A normal Activity poll must not wait on unrelated metadata collectors.
        if (metadata.value[id]?.incompleteRead != false) retryReads.emit(id)
        val snapshot = combine(metadata, ownershipChecks) { all, _ -> all[id] }
            .first { it != null || !current() }
        return snapshot?.accountMetadata?.swaps?.swapIds
            ?.firstOrNull { it.depositAddress == depositAddress && current() }
            ?.let { saved ->
                val updates = metadata.mapNotNull { all ->
                    all[id]?.accountMetadata?.swaps?.swapIds
                        ?.singleOrNull { it.depositAddress == depositAddress && current() }
                        ?.toBusinessObject(simpleSwapAssetProvider)
                }.distinctUntilChanged()
                TrackedSwap(
                    saved.toBusinessObject(simpleSwapAssetProvider),
                    account, version, updates, ownershipChecks, settlements, current,
                )
            }
    }

    override suspend fun updateSwap(tracked: TrackedSwap, result: SwapQuoteStatus) {
        if (!tracked.current()) return
        val saved = updateMetadataLocked(tracked.version, tracked.account) { key ->
            if (!tracked.current()) return@updateMetadataLocked false
            // Closing the polling screen must not split an admitted local write from its notification.
            currentCoroutineContext().ensureActive()
            withContext(NonCancellable) {
                metadataDataSource.updateSwap(
                    depositAddress = tracked.saved.depositAddress,
                    amountOutFormatted = result.amountOutFormatted,
                    status = result.status,
                    mode = result.mode,
                    origin = simpleSwapAssetProvider.get(
                        result.originAsset.tokenTicker, result.originAsset.chainTicker
                    ),
                    destination = simpleSwapAssetProvider.get(
                        result.destinationAsset.tokenTicker, result.destinationAsset.chainTicker
                    ),
                    key = key,
                    refund = result.refundedFormatted,
                    payoutUnconfirmed = result is UnconfirmedPayout,
                    statusUpdatedAt = result.statusUpdatedAt,
                    references = SwapReportReferences(result.reportedTransactionHashes(), result.refundHash()),
                ) { refund ->
                    // Other observers need partial refunds and their corrections in commit order.
                    if (refund != null || result.status.isSettlement || result is UnconfirmedPayout) {
                        tracked.settlements.publish(tracked, result, refund)
                    }
                }
            }
        }
        // Returning normally also lets the poller display the response. A refused refund must not bypass ordering.
        check(saved || !tracked.current()) { "Could not confirm the latest settlement" }
    }

    override fun observeTransactionMetadata(transaction: Transaction): Flow<TransactionMetadata> {
        val txId = transaction.id.txIdString()
        val depositAddress = transaction.recipient

        val owner = transaction.accountUuid
        val noteOwner = owner?.let { TransactionNoteOwner(it, walletWriteAccess.token()) }
        val snapshots = if (owner == null) selectedMetadata else metadata.map { it[owner] }

        return snapshots.onStart {
            // A failed shared reader can outlive this screen while Activity is still observing it.
            val id = owner ?: accountDataSource.allAccounts.value
                ?.singleOrNull { it.isSelected }?.sdkAccount?.accountUuid
            if (id != null) retryReads.emit(id)
        }.filterNotNull().map { snapshot ->
            val accountMetadata = snapshot.accountMetadata
            val swapMetadata =
                if (depositAddress != null) {
                    accountMetadata.swaps.swapIds.find { it.depositAddress == depositAddress }
                } else {
                    null
                }
            TransactionMetadata(
                isBookmarked = accountMetadata.bookmarked.find { it.txId == txId }?.isBookmarked == true,
                isRead = accountMetadata.read.any { it == txId },
                note = accountMetadata.annotations.find { it.txId == txId }?.content,
                swapMetadata = swapMetadata?.toBusinessObject(simpleSwapAssetProvider),
                noteOwner = noteOwner.takeIf { snapshot.isWritable },
                incompleteRead = snapshot.incompleteRead,
            )
        }.distinctUntilChanged()
    }

    override fun observeActivityMetadata(): Flow<ActivityMetadata?> =
        combine(selectedSnapshot, failedReads) { entry, failures ->
            val (id, data) = entry ?: return@combine null
            val owner = TransactionNoteOwner(id, walletWriteAccess.token())
            if (data == null && owner !in failures) return@combine null
            Triple(owner, data, owner in failures || data?.incompleteRead != false)
        }.distinctUntilChanged().map { state ->
            state?.let { (owner, data, failed) ->
                val retry = if (failed) retryActivity(owner) else null
                ActivityMetadata(owner, data, simpleSwapAssetProvider, retry)
            }
        }

    private fun retryActivity(owner: TransactionNoteOwner): () -> Unit = {
        scope.launch {
            val id = owner.accountUuid
            if (accountDataSource.selectedAccount.first()?.sdkAccount?.accountUuid != id) return@launch
            if (!walletWriteAccess.permits(owner.token)) return@launch
            if (owner in failedReads.value || metadata.value[id]?.incompleteRead == true) retryReads.emit(id)
        }
    }

    override fun observeLastUsedAssetHistory(): Flow<Set<SimpleSwapAsset>?> =
        selectedMetadata
            .map {
                it
                    ?.accountMetadata
                    ?.swaps
                    ?.lastUsedAssetHistory
                    ?.toSimpleAssetSet()
            }.distinctUntilChangedBy { it?.toList() }

    override fun observeColor(accountUuid: AccountUuid): Flow<Color?> =
        metadata.map { it[accountUuid]?.accountMetadata?.appearance?.color }.distinctUntilChanged()

    /**
     * [account]'s metadata: [initial] first, the content [metadata] already holds or null, so a slow
     * key never holds back the other accounts and a change of the account set never blanks a known
     * entry; then the content as it changes, without the data source's leading null. A failure is
     * logged and keeps the last content.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeMetadata(account: WalletAccount, initial: MetadataV3?, version: Long): Flow<MetadataV3?> {
        val id = account.sdkAccount.accountUuid
        return retryReads.filter { it == id && metadata.value[id]?.incompleteRead == true }
            .onStart { emit(id) }
            .flatMapLatest { readAccountMetadata(account, version) }
            .onStart { emit(initial) }
    }

    private fun readAccountMetadata(account: WalletAccount, version: Long) =
        flow<MetadataV3?> {
            val key = getMetadataKey(account, version) ?: return@flow
            emitAll(metadataDataSource.observe(key, version).dropWhile { it == null })
        }.retryWhen { failure, _ ->
            currentCoroutineContext().ensureActive()
            if (failure !is Exception) throw failure
            Twig.error { "Unable to read metadata: ${failure.javaClass.simpleName}" }
            val owner = TransactionNoteOwner(account.sdkAccount.accountUuid, version)
            try {
                // Advertise Reload only after the reader can receive it.
                retryReads.onSubscription { failedReads.update { it + owner } }.first { it == owner.accountUuid }
                walletWriteAccess.permits(version)
            } finally {
                failedReads.update { it - owner }
            }
        }

    override suspend fun setAccountColor(account: WalletAccount, color: Color): Boolean {
        val edit = kotlinx.coroutines.currentCoroutineContext()[AccountEdit]
        val version = edit?.version ?: walletWriteAccess.token()
        val save: suspend (MetadataKey) -> Boolean = { key ->
            account.checkAccountEdit()
            metadataDataSource.setAccountColor(color = color, key = key)
        }
        return if (edit == null) {
            updateMetadataAndAwait(account, version, save)
        } else {
            account.checkAccountEdit()
            scope.async(edit) { updateMetadataLocked(version, account, save) }.await()
        }
    }

    override suspend fun delete() = mutex.withLock { metadataDataSource.delete() }

    private suspend fun updateMetadataAndAwait(
        account: WalletAccount,
        version: Long,
        block: suspend (MetadataKey) -> Boolean
    ): Boolean {
        return scope.async { updateMetadataLocked(version, account, block) }.await()
    }

    /**
     * All writes use the original account, even when selection changes while waiting for its key.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun updateMetadataLocked(
        version: Long,
        account: WalletAccount,
        block: suspend (MetadataKey) -> Boolean
    ): Boolean = try {
        val key = getMetadataKey(account, version)
        key != null && walletWriteAccess.write(version) {
            mutex.withLock {
                if (!walletWriteAccess.permits(version)) return@withLock false
                block(key).also { isSaved ->
                    if (!isSaved) Twig.error { "Unable to save metadata" }
                }
            }
        } == true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Twig.error { "Unable to update metadata: ${e.javaClass.simpleName}" }
        false
    }

    /**
     * [account]'s key from the key storage, read without a lock; or derived from the seed and, for
     * every account but the Zodl one, the account's viewing key, then stored. Derivations run one at
     * a time and check the storage again first, so two readers never derive the same key twice.
     * Only storing the key needs the wallet write lock, which admits the captured generation.
     */
    private suspend fun getMetadataKey(account: WalletAccount, version: Long): MetadataKey? {
        if (!walletWriteAccess.permits(version)) return null
        val uuid = account.sdkAccount.accountUuid
        return metadataKeyStorageProvider.get(uuid) ?: keyMutex.withLock {
            if (!walletWriteAccess.permits(version)) return@withLock null
            val key = metadataKeyStorageProvider.get(uuid)

            if (key != null) {
                key
            } else {
                account.checkAccountEdit()
                val persistableWallet = persistableWalletProvider.requirePersistableWallet()
                val zashiAccount = accountDataSource.getZashiAccount()
                val newKey =
                    MetadataKey.derive(
                        seedPhrase = persistableWallet.seedPhrase,
                        network = persistableWallet.network,
                        zashiAccount = zashiAccount,
                        ufvk =
                            when (account) {
                                is KeystoneAccount -> account.sdkAccount.ufvk
                                is LedgerAccount -> account.sdkAccount.ufvk
                                is ViewOnlyAccount -> account.sdkAccount.ufvk
                                is ZodlAccount -> null
                            }
                    )
                walletWriteAccess.write(version) {
                    account.checkAccountEdit()
                    metadataKeyStorageProvider.store(uuid, newKey)
                    newKey
                }
            }
        }
    }

    // Recent choices only affect suggestions. Keep stored records intact if one key is unusable.
    private fun Set<String>.toSimpleAssetSet() =
        distinctBy { it.lowercase() }
            .mapNotNull { key ->
                val token = key.substringBefore(':')
                val chain = key.substringAfter(':', "")
                if (token.isBlank() || chain.isBlank() || ':' in chain) return@mapNotNull null
                simpleSwapAssetProvider.get(tokenTicker = token, chainTicker = chain)
            }.toSet()
}

data class SwapFundingReservation(
    val proposal: SwapTransactionProposal,
    val account: WalletAccount,
    val version: Long,
    val id: String,
)

data class TransactionMetadata(
    val isBookmarked: Boolean,
    val isRead: Boolean,
    val note: String?,
    val swapMetadata: TransactionSwapMetadata?,
    internal val noteOwner: TransactionNoteOwner? = null,
    internal val incompleteRead: Boolean = false,
)

data class TransactionNoteOwner(val accountUuid: AccountUuid, val token: Long)

internal class TransactionNoteSessionExpiredException : IllegalStateException()

class TrackedSwap(
    val saved: TransactionSwapMetadata,
    val account: WalletAccount,
    val version: Long,
    val updates: Flow<TransactionSwapMetadata> = emptyFlow(),
    val ownershipChecks: Flow<Unit> = emptyFlow(),
    val settlements: SwapSettlements = SwapSettlements(),
    val current: () -> Boolean,
)

data class TransactionSwapMetadata(
    val depositAddress: String,
    val provider: String,
    val totalFees: Zatoshi,
    val totalFeesUsd: BigDecimal,
    val lastUpdated: Instant,
    val origin: SimpleSwapAsset,
    val destination: SimpleSwapAsset,
    val mode: SwapMode,
    val recordedStatus: SwapStatus?,
    val amountOutFormatted: BigDecimal,
    val fundingNotSubmitted: Boolean = false,
    val hasFundingReservation: Boolean = false,
    val originalDepositDeadline: Instant? = null,
    val originalMinimumDeposit: BigDecimal? = null,
    val approvedRefundHash: String? = null,
    val approvedOrigin: ApprovedSwapAsset? = null,
    val approvedDestination: ApprovedSwapAsset? = null,
    val refund: BigDecimal? = null,
    // CrossPay fixes the payout. Other swaps keep the approved minimum separately from live amounts.
    val approvedOutput: BigDecimal? = null,
    val approvedRecipientHash: String? = null,
    val unverifiedPayment: Boolean = false,
    val payoutUnconfirmed: Boolean = false,
    val lastDatedReport: Instant? = null,
    val reportedIdHashes: List<String> = emptyList(),
    val refundAddressConflict: Boolean = false,
) {
    // Recheck a legacy report only when the user opens its details.
    internal val needsBackgroundRefresh get() = !unverifiedPayment && !status.isTerminal

    val status: SwapStatus
        get() = recordedStatus ?: if (mode == SwapMode.FLEX_INPUT) SwapStatus.SUCCESS else SwapStatus.PENDING

    internal fun outgoingStatus(transaction: SendTransaction, liveStatus: SwapStatus? = null): SwapStatus {
        if (liveStatus == null && unverifiedPayment) return SwapStatus.PENDING
        val settlement = liveStatus ?: recordedStatus
        // An explicit settlement can outlive a stale local funding transaction state.
        return when {
            fundingNotSubmitted && (settlement == null || settlement == SwapStatus.PENDING) -> SwapStatus.PENDING
            transaction is SendTransaction.Failed && (settlement == null || settlement == SwapStatus.PENDING) ->
                SwapStatus.FAILED
            else -> settlement ?: status
        }
    }
}

internal fun SwapMetadataV3.toBusinessObject(
    simpleSwapAssetProvider: SimpleSwapAssetProvider
): TransactionSwapMetadata {
    val origin = simpleSwapAssetProvider.get(tokenTicker = fromAsset.token, chainTicker = fromAsset.chain)
    val unchecked = origin is ZecSimpleSwapAsset && exactInput == false &&
        status == SwapStatus.SUCCESS && !outputVerified
    return TransactionSwapMetadata(
        depositAddress = depositAddress,
        lastUpdated = lastUpdated,
        origin = origin,
        destination =
            toAsset.let {
                simpleSwapAssetProvider.get(tokenTicker = it.token, chainTicker = it.chain)
            },
        mode =
            if (origin is ZecSimpleSwapAsset) {
                when (exactInput) {
                    true -> SwapMode.EXACT_INPUT
                    false -> SwapMode.EXACT_OUTPUT
                    null -> SwapMode.EXACT_INPUT
                }
            } else {
                SwapMode.FLEX_INPUT
            },
        recordedStatus = status.takeUnless { unchecked },
        unverifiedPayment = unchecked,
        payoutUnconfirmed = payoutUnconfirmed && status == SwapStatus.PROCESSING,
        lastDatedReport = lastDatedReport,
        reportedIdHashes = reportedIdHashes,
        refundAddressConflict = refundAddressConflict,
        amountOutFormatted = amountOutFormatted ?: BigDecimal(0),
        provider = provider,
        totalFees = totalFees,
        totalFeesUsd = totalFeesUsd,
        fundingNotSubmitted = fundingNotSubmitted,
        hasFundingReservation = fundingReservation != null,
        originalDepositDeadline = originalDepositDeadlineMillis?.let(Instant::ofEpochMilli),
        originalMinimumDeposit = originalMinimumDeposit?.takeIf { it.signum() > 0 },
        approvedRefundHash = approvedRefundHash,
        approvedOrigin = approvedOrigin,
        approvedDestination = approvedDestination,
        approvedOutput = approvedOutput,
        approvedRecipientHash = approvedRecipientHash,
        // Preserve an explicit correction to zero. Only positive refunds are displayed.
        refund = refund?.takeIf { it.signum() >= 0 },
    )
}
