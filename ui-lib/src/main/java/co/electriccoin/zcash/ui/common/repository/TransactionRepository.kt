package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.SubmitRejection
import android.content.Context
import co.electriccoin.zcash.ui.screen.donation.DonationPreferences
import co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.BlockHeight
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOutput
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.TransactionRecipient
import cash.z.ecc.android.sdk.model.TransactionState
import cash.z.ecc.android.sdk.model.TransactionState.Confirmed
import cash.z.ecc.android.sdk.model.TransactionState.Expired
import cash.z.ecc.android.sdk.model.TransactionState.Pending
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.spackle.Twig
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEmpty
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.withContext
import java.time.Instant
import kotlin.time.Duration.Companion.seconds

data class MemoMatches(val ids: Set<TransactionId>? = null, val retry: (() -> Unit)? = null)

interface TransactionRepository {
    val transactions: Flow<List<Transaction>?>

    suspend fun getMemos(transaction: Transaction): List<String>

    fun observeTransaction(txId: String): Flow<Transaction?>

    fun observeTransactionsByMemo(memo: String): Flow<MemoMatches>

    fun stillContains(payment: Transaction): Boolean

    suspend fun getTransactions(): List<Transaction>

    suspend fun getTaxTransactions(accountUuid: AccountUuid): List<Transaction>

    suspend fun resolveWalletAddress(address: String): WalletAddress?
}

class TransactionRepositoryImpl(
    accountDataSource: AccountDataSource,
    private val synchronizerProvider: SynchronizerProvider,
    context: Context? = null,
    private val metadataRepository: MetadataRepository? = null,
) : TransactionRepository {
    private val donationPreferences = context?.let(::DonationPreferences)
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    @OptIn(ExperimentalCoroutinesApi::class)
    @Suppress("TooGenericExceptionCaught")
    override val transactions: kotlinx.coroutines.flow.StateFlow<List<Transaction>?> =
        accountDataSource
            .selectedAccount
            .map { it?.sdkAccount?.accountUuid }
            .distinctUntilChanged()
            .flatMapLatest { uuid ->
                if (uuid == null) {
                    flowOf(null)
                } else {
                    synchronizerProvider
                        .synchronizer
                        .flatMapLatest { synchronizer ->
                            if (synchronizer == null) {
                                flowOf(null)
                            } else {
                                // The same transaction can appear in two accounts with different change outputs.
                                val enhancedTxCache = mutableMapOf<String, TxDetails>()
                                val ownAddressCache = mutableMapOf<AccountUuid, String>()
                                val normalizedTransactions =
                                    combine(
                                        synchronizer.getTransactions(uuid),
                                        synchronizer.status
                                    ) { transactions, status ->
                                        transactions.map { normalize(it, status == Synchronizer.Status.SYNCING) }
                                    }.distinctUntilChanged()

                                normalizedTransactions
                                    .conflate()
                                    .combine(synchronizer.rejectedTransactions) { transactions, rejections ->
                                        val now = Instant.now()

                                        // Refresh via batched queries whenever any tx is not yet cached,
                                        // which includes every unenhanced tx since those are never stored.
                                        val needsRefresh =
                                            transactions.any { transaction ->
                                                transaction.raw == null ||
                                                    transaction.txId.txIdString() !in enhancedTxCache
                                            }
                                        val freshDetails =
                                            if (needsRefresh) {
                                                try {
                                                    coroutineScope {
                                                        val outputsDeferred =
                                                            async { synchronizer.getTransactionOutputs() }
                                                        val recipientsDeferred =
                                                            async { synchronizer.getRecipients() }
                                                        val batchedOutputs = outputsDeferred.await()
                                                        val batchedRecipients = recipientsDeferred.await()
                                                        transactions.associate { transaction ->
                                                            val recipients =
                                                                batchedRecipients[transaction.txId].orEmpty()
                                                            val target = receiptRecipient(
                                                                recipients, uuid, transaction.awaitingDetails
                                                            )
                                                            val details = TxDetails(
                                                                recipients = recipients,
                                                                outputs = batchedOutputs[transaction.txId].orEmpty(),
                                                                recipient = target.address ?: target.account?.let {
                                                                    ownUnifiedAddress(synchronizer, it, ownAddressCache)
                                                                },
                                                                recipientKind = target.kind,
                                                            )
                                                            val key = transaction.txId.txIdString()
                                                            if (transaction.raw != null) {
                                                                enhancedTxCache[key] = details
                                                            }
                                                            key to details
                                                        }
                                                    }
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (e: Exception) {
                                                    Twig.error(e) { "Batched transaction enhancement failed" }
                                                    emptyMap()
                                                }
                                            } else {
                                                emptyMap()
                                            }

                                        transactions
                                            .map { transaction ->
                                                val key = transaction.txId.txIdString()
                                                val details =
                                                    freshDetails[key]
                                                        ?: enhancedTxCache[key]?.takeIf { transaction.raw != null }
                                                        ?: TxDetails(outputs = emptyList(), recipient = null)
                                                createTransaction(
                                                    transaction, details, uuid, rejections[transaction.txId]
                                                ).also { mapped ->
                                                    val recipient = mapped.recipient
                                                    if (mapped is SendTransaction.Success && recipient != null) {
                                                        if (recipient == DonationPolicy.recipient()) {
                                                            mapped.timestamp?.toEpochMilli()?.let {
                                                                donationPreferences?.recordDonationCompleted(it)
                                                            }
                                                        } else {
                                                            val accountMetadata = metadataRepository?.metadata?.value
                                                                ?.get(uuid)?.accountMetadata
                                                            if (accountMetadata != null &&
                                                                accountMetadata.swaps.swapIds.none {
                                                                    it.depositAddress == recipient
                                                                }
                                                            ) {
                                                                donationPreferences?.recordSuccessfulTransaction()
                                                            }
                                                        }
                                                    }
                                                }
                                            }.sortedByDescending { transaction ->
                                                transaction.timestamp ?: now
                                            }
                                    }
                            }
                        }.onStart { emit(null) }
                }
            }.retryWhen { cause, attempt ->
                if (cause is CancellationException) {
                    false
                } else {
                    Twig.error(cause) { "Transactions flow failed; retrying" }
                    emit(null)
                    delay(attempt.coerceAtMost(TRANSACTIONS_RETRY_DELAY_CAP).seconds)
                    true
                }
            }.stateIn(
                scope = scope,
                started = SharingStarted.Lazily,
                initialValue = null
            )

    private fun createTransaction(
        transaction: TransactionOverview,
        details: TxDetails,
        accountUuid: AccountUuid,
        verdict: SubmitRejection?,
    ): Transaction {
        val rejection = transaction.activeRejection(verdict)
        return when (if (rejection != null) Expired else transaction.transactionState) {
            Expired -> {
                when {
                    transaction.isShielding -> {
                        ShieldTransaction.Failed(
                            rejection = rejection,
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.totalSpent,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.netValue,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }

                    transaction.isSentTransaction -> {
                        SendTransaction.Failed(
                            rejection = rejection,
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = sentTransactionAmount(transaction),
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.feePaid,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipientKind = details.recipientKind,
                            recipient = details.recipient
                        )
                    }

                    else -> {
                        ReceiveTransaction.Failed(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.netValue,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }
                }
            }

            Confirmed -> {
                when {
                    transaction.isShielding -> {
                        ShieldTransaction.Success(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.totalSpent,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.netValue,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }

                    transaction.isSentTransaction -> {
                        SendTransaction.Success(
                            canRepeatPayment = hasOneExternalPayment(
                                details.recipients, accountUuid, transaction.awaitingDetails
                            ),
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = sentTransactionAmount(transaction),
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.feePaid,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipientKind = details.recipientKind,
                            recipient = details.recipient
                        )
                    }

                    else -> {
                        ReceiveTransaction.Success(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.netValue,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }
                }
            }

            Pending -> {
                when {
                    transaction.isShielding -> {
                        ShieldTransaction.Pending(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.totalSpent,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.netValue,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }

                    transaction.isSentTransaction -> {
                        SendTransaction.Pending(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = sentTransactionAmount(transaction),
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            fee = transaction.feePaid,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipientKind = details.recipientKind,
                            recipient = details.recipient
                        )
                    }

                    else -> {
                        ReceiveTransaction.Pending(
                            timestamp = createTimestamp(transaction),
                            transactionOutputs = details.outputs,
                            amount = transaction.netValue,
                            id = transaction.txId,
                            memoCount = transaction.memoCount,
                            overview = transaction,
                            accountUuid = accountUuid,
                            recipient = null
                        )
                    }
                }
            }
        }
    }

    // MOB-1577: minedHeight == null alone used to fall straight to `isSyncing -> Pending`, so an
    // Expired transaction flickered back to Pending on every sync cycle. transactionState carries
    // the terminal Expired classification through explicitly instead of re-deriving it here.
    internal fun createTransactionState(
        minedHeight: BlockHeight?,
        transactionState: TransactionState,
        isSyncing: Boolean
    ): TransactionState? =
        when {
            minedHeight != null -> Confirmed
            transactionState == Expired -> null
            isSyncing -> Pending
            else -> null
        }

    override suspend fun getMemos(transaction: Transaction): List<String> =
        withContext(Dispatchers.IO) {
            synchronizerProvider
                .getSynchronizer()
                .getMemos(transaction.overview)
                .mapNotNull { memo -> memo.takeIf { it.isNotEmpty() } }
                .toList()
        }

    override fun observeTransaction(txId: String): Flow<Transaction?> =
        transactions
            .map { transactions ->
                transactions?.find { it.id.txIdString() == txId }
            }

    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeTransactionsByMemo(memo: String): Flow<MemoMatches> =
        synchronizerProvider
            .synchronizer
            .flatMapLatest { synchronizer ->
                if (synchronizer == null) return@flatMapLatest flowOf(MemoMatches())
                flow {
                    emitAll(synchronizer.getTransactionsByMemoSubstring(memo))
                }.map { MemoMatches(it.toSet()) }.onEmpty {
                    emit(MemoMatches(emptySet()))
                }.onStart {
                    // StateFlow can skip the disconnected state between two engines.
                    emit(MemoMatches())
                }.retryWhen { cause, _ ->
                    // Keep retry local so a replacement engine can start without waiting for a tap.
                    currentCoroutineContext().ensureActive()
                    if (cause is Error) throw cause
                    val retry = CompletableDeferred<Unit>()
                    emit(MemoMatches(emptySet()) { retry.complete(Unit) })
                    retry.await()
                    true
                }
            }.distinctUntilChanged()

    override fun stillContains(payment: Transaction): Boolean = transactions.value?.contains(payment) == true

    override suspend fun getTransactions(): List<Transaction> = transactions.filterNotNull().first()

    // The selected history is replayed and can still belong to a previously selected account.
    // CSV rows need the overview and rejection state only, never recipient metadata or memos.
    override suspend fun getTaxTransactions(accountUuid: AccountUuid): List<Transaction> {
        val engine = checkNotNull(synchronizerProvider.synchronizer.value)
        val tip = synchronizerProvider.syncedTip(engine)
        val overviews = engine.getTransactions(accountUuid).first()
        val rejections = engine.rejectedTransactions.first()
        val details = TxDetails(outputs = emptyList(), recipient = null)
        val rows = overviews.map {
            createTransaction(normalize(it, false), details, accountUuid, rejections[it.txId])
        }.sortedByDescending { it.timestamp }
        check(synchronizerProvider.syncedTip(engine) == tip)
        return rows
    }

    override suspend fun resolveWalletAddress(address: String): WalletAddress? =
        when (synchronizerProvider.getSynchronizer().validateAddress(address)) {
            AddressType.Shielded -> WalletAddress.Sapling.new(address)
            AddressType.Tex -> WalletAddress.Tex.new(address)
            AddressType.Transparent -> WalletAddress.Transparent.new(address)
            AddressType.Unified -> WalletAddress.Unified.new(address)
            else -> null
        }

    /**
     * Resolves the wallet's own unified address for [uuid] — the display recipient of a
     * wallet-internal transaction (e.g. an Orchard->Ironwood pool migration), whose outputs
     * carry only the receiving account and no stored address string in the wallet database.
     * Failures degrade to null (the detail screen renders the row empty), rethrowing
     * cancellation per the coroutine exception-handling convention.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun ownUnifiedAddress(
        synchronizer: Synchronizer,
        uuid: AccountUuid,
        ownAddressCache: MutableMap<AccountUuid, String>,
    ): String? =
        ownAddressCache[uuid] ?: try {
            synchronizer
                .getAccounts()
                .firstOrNull { it.accountUuid == uuid }
                ?.let { synchronizer.getUnifiedAddress(it) }
                ?.also { ownAddressCache[uuid] = it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
}

sealed interface Transaction {
    val rejection: SubmitRejection? get() = null
    val id: TransactionId
    val accountUuid: AccountUuid?
    val amount: Zatoshi
    val memoCount: Int
    val timestamp: Instant?
    val transactionOutputs: List<TransactionOutput>
    val overview: TransactionOverview
    val fee: Zatoshi?
    val recipient: String?
}

enum class RecipientKind { PAYMENT, MULTIPLE, WALLET_ADDRESS }

sealed interface SendTransaction : Transaction {
    val recipientKind: RecipientKind

    data class Success(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val fee: Zatoshi?,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
        val canRepeatPayment: Boolean = false,
        override val recipientKind: RecipientKind = RecipientKind.PAYMENT,
    ) : SendTransaction

    data class Pending(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val fee: Zatoshi?,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
        override val recipientKind: RecipientKind = RecipientKind.PAYMENT,
    ) : SendTransaction

    data class Failed(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val fee: Zatoshi?,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
        override val rejection: SubmitRejection? = null,
        override val recipientKind: RecipientKind = RecipientKind.PAYMENT,
    ) : SendTransaction
}

sealed interface ReceiveTransaction : Transaction {
    override val fee: Zatoshi?
        get() = null

    data class Success(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
    ) : ReceiveTransaction

    data class Pending(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
    ) : ReceiveTransaction

    data class Failed(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
    ) : ReceiveTransaction
}

sealed interface ShieldTransaction : Transaction {
    data class Success(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val fee: Zatoshi?,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
    ) : ShieldTransaction

    data class Pending(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val timestamp: Instant?,
        override val memoCount: Int,
        override val fee: Zatoshi?,
        override val transactionOutputs: List<TransactionOutput>,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
    ) : ShieldTransaction

    data class Failed(
        override val id: TransactionId,
        override val amount: Zatoshi,
        override val memoCount: Int,
        override val timestamp: Instant?,
        override val transactionOutputs: List<TransactionOutput>,
        override val fee: Zatoshi?,
        override val overview: TransactionOverview,
        override val recipient: String?,
        override val accountUuid: AccountUuid? = null,
        override val rejection: SubmitRejection? = null,
    ) : ShieldTransaction
}

val Transaction.isPending: Boolean
    get() = this is SendTransaction.Pending || this is ShieldTransaction.Pending || this is ReceiveTransaction.Pending

private data class TxDetails(
    val outputs: List<TransactionOutput>,
    val recipients: List<TransactionRecipient> = emptyList(),
    val recipient: String?,
    val recipientKind: RecipientKind = RecipientKind.PAYMENT,
)

/**
 * For an ordinary external send, [TransactionOverview.netValue] correctly nets out change
 * returned to this account. A same-account transfer can debit only the fee. Use
 * [TransactionOverview.totalReceived] when the following shapes identify a transfer:
 * - A fully decoded cross-pool transfer (e.g. a pool migration), where the scanner's change-detection
 *   heuristic misclassifies the crossing output as change ([TransactionOverview.sentNoteCount]
 *   and [TransactionOverview.receivedNoteCount] both end up 0).
 * - A *pending* (not-yet-broadcast) migration transaction read from `v_transactions_with_pending_migrations`,
 *   which has a different shape: `sentNoteCount == 0` but `receivedNoteCount >= 1`. Requires
 *   [TransactionOverview.raw] `== null` AND [TransactionOverview.minedHeight] `== null` to
 *   distinguish from ordinary sends: [Zip318Kind.TRANSFER] is deliberately built in canonical
 *   shape to blend into the migration anonymity set ("Nothing observable on chain separates
 *   such a payment from a wallet's own transfer"), so shape alone is insufficient. An ordinary
 *   send to a third party can also have [Zip318Kind.TRANSFER], and those must show [netValue]
 *   (nothing comes back). The `raw == null && minedHeight == null` gates ensure we only apply
 *   [totalReceived] to genuinely not-yet-broadcast rows (for which the migration schema provides
 *   the crossing amount). A mined transaction can have `raw == null` indefinitely if unenhanced
 *   after a restore, so [minedHeight] != null is the terminal indicator of confirmation.
 */
internal fun sentTransactionAmount(transaction: TransactionOverview): Zatoshi =
    if (transaction.awaitingDetails) {
        transaction.netValue
    } else if ((transaction.sentNoteCount == 0 && transaction.receivedNoteCount == 0) ||
        (
            transaction.raw == null && transaction.minedHeight == null &&
                (transaction.zip318Kind == Zip318Kind.PREPARATION || transaction.zip318Kind == Zip318Kind.TRANSFER)
        )
    ) {
        transaction.totalReceived
    } else {
        transaction.netValue
    }

// A mined outgoing payment may show only the change until the SDK downloads the full transaction.
internal val TransactionOverview.awaitingDetails: Boolean
    get() = minedHeight != null && raw == null

internal data class ReceiptRecipient(
    val address: String? = null,
    val account: AccountUuid? = null,
    val kind: RecipientKind = RecipientKind.PAYMENT,
)

internal fun receiptRecipient(
    recipients: List<TransactionRecipient>,
    owner: AccountUuid,
    awaitingDetails: Boolean = false,
): ReceiptRecipient {
    val known = if (awaitingDetails) recipients.filter { it.accountUuid == null } else recipients
    if (known.isEmpty() && awaitingDetails) return ReceiptRecipient()
    val payments = known.filter { it.accountUuid != owner }
        .ifEmpty { known }
        .distinctBy { it.accountUuid to it.addressValue }
    val external = payments.filter { it.accountUuid == null }
    val candidates = external.ifEmpty { payments }
    val address = candidates.firstNotNullOfOrNull { it.addressValue?.takeIf(String::isNotBlank) }
    val multiple = payments.size > 1 && payments.any { it.accountUuid != owner }
    // Never present change as an unknown payee, or an account lookup as the original address.
    return when {
        multiple -> ReceiptRecipient(address = address, kind = RecipientKind.MULTIPLE)
        address != null || external.isNotEmpty() -> ReceiptRecipient(address)
        else -> ReceiptRecipient(account = payments.firstOrNull()?.accountUuid, kind = RecipientKind.WALLET_ADDRESS)
    }
}

private const val TRANSACTIONS_RETRY_DELAY_CAP = 10L

internal fun TransactionOverview.activeRejection(verdict: SubmitRejection?): SubmitRejection? =
    verdict?.takeIf { (isSentTransaction || isShielding) && minedHeight == null && transactionState == Pending }

internal fun hasOneExternalPayment(
    recipients: List<TransactionRecipient>,
    owner: AccountUuid,
    awaitingDetails: Boolean = false,
): Boolean =
    !awaitingDetails && recipients.filter { it.accountUuid != owner }.singleOrNull()?.let {
        it.accountUuid == null && !it.addressValue.isNullOrBlank()
    } == true

private fun TransactionRepositoryImpl.normalize(tx: TransactionOverview, syncing: Boolean): TransactionOverview =
    if (tx.isSentTransaction) {
        tx.copy(
            transactionState = createTransactionState(tx.minedHeight, tx.transactionState, syncing)
                ?: tx.transactionState
        )
    } else {
        tx
    }

private suspend fun SynchronizerProvider.syncedTip(engine: Synchronizer): BlockHeight {
    check(engine.status.first() == Synchronizer.Status.SYNCED)
    check(engine.isChainTipFresh.value)
    val tip = checkNotNull(engine.networkHeight.value)
    check(checkNotNull(engine.fullyScannedHeight.value).value >= tip.value)
    check(isCurrentSynchronizer(engine))
    return tip
}

private fun createTimestamp(overview: TransactionOverview): Instant? =
    overview.blockTimeEpochSeconds?.let { Instant.ofEpochSecond(it) }
