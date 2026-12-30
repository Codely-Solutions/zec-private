package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.design.util.combine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch

class GetTransactionDetailByIdUseCase(
    private val transactionRepository: TransactionRepository,
    private val addressBookRepository: AddressBookRepository,
    private val metadataRepository: MetadataRepository,
    private val getSwapStatus: GetSwapStatusUseCase
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(txId: String): Flow<DetailedTransactionData?> =
        flow {
            var previous: Transaction? = null
            transactionRepository.observeTransaction(txId).distinctUntilChanged().collect { current ->
                val changedOwner = previous != null && previous?.accountUuid != current?.accountUuid
                previous = current
                emit(current to changedOwner)
            }
        }.flatMapLatest { (current, changedOwner) ->
            flow<DetailedTransactionData?> {
                if (current == null || changedOwner) emit(null)
                if (current != null) emitAll(details(current))
            }
        }.buffer(0)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun details(current: Transaction) =
        channelFlow {
            val requestSwipeReloadPipeline = MutableSharedFlow<Unit>()

            val reloadHandle =
                object : ReloadHandle {
                    override fun requestReload() {
                        launch {
                            requestSwipeReloadPipeline.emit(Unit)
                        }
                    }
                }

            val address = current.recipient
            val memosFlow = loadMemos(current)
            val metadataFlow = metadataRepository.observeTransactionMetadata(current).distinctUntilChanged()
            val contactFlow = if (address == null) {
                flowOf(ContactLookup(null))
            } else {
                addressBookRepository.lookupContact(address)
            }

            val swapFlow =
                requestSwipeReloadPipeline
                    .onStart { emit(Unit) }
                    .flatMapLatest {
                        metadataFlow
                            .map { it.swapMetadata != null }
                            .distinctUntilChanged()
                            .flatMapLatest { hasMetadata ->
                                if (hasMetadata && address != null) getSwapStatus.observe(address) else flowOf(null)
                            }.distinctUntilChanged()
                    }

            val recipientFlow = flow {
                emit(address?.let { transactionRepository.resolveWalletAddress(it) })
            }

            combine(
                flowOf(current),
                memosFlow,
                metadataFlow,
                contactFlow,
                swapFlow,
                recipientFlow
            ) { transaction, memos, metadata, contact, swap, recipient ->
                val receipt = swap?.withCurrentSettlement(metadata.swapMetadata)
                DetailedTransactionData(
                    transaction = transaction,
                    memos = memos.values,
                    memoRetry = memos.retry,
                    contact = contact?.match,
                    contactLoaded = contact != null,
                    metadata = metadata,
                    swap = receipt,
                    recipient = recipient,
                    reloadHandle = receipt?.payoutRetry ?: reloadHandle,
                )
            }.collect {
                send(it)
            }

            awaitClose {
                // do nothing
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private data class MemoRead(val values: List<String>? = null, val retry: ReloadHandle? = null)

    private fun loadMemos(current: Transaction) = flow {
        while (true) {
            emit(MemoRead())
            val messages = runCatchingRecoverable { transactionRepository.getMemos(current) }.getOrNull()
            if (messages != null) {
                emit(MemoRead(messages))
                return@flow
            }
            // A failed read never means the original payment had no memo.
            val retry = CompletableDeferred<Unit>()
            emit(MemoRead(retry = object : ReloadHandle {
                override fun requestReload() {
                    retry.complete(Unit)
                }
            }))
            retry.await()
        }
    }
}

data class DetailedTransactionData(
    val transaction: Transaction,
    val memos: List<String>?,
    val contact: EnhancedABContact?,
    val metadata: TransactionMetadata,
    val swap: SwapQuoteStatusData?,
    val reloadHandle: ReloadHandle,
    val recipient: WalletAddress?,
    val contactLoaded: Boolean = true,
    val memoRetry: ReloadHandle? = null,
) {
    internal val unknownDeposit: Boolean
        get() = transaction is SendTransaction && metadata.incompleteRead && metadata.swapMetadata == null

    internal val repeatCandidate: Boolean
        get() {
            val sent = transaction as? SendTransaction.Success ?: return false
            val fee = sent.fee ?: return false
            return sent.canRepeatPayment && recipient != null &&
                recipient.address == sent.recipient && sent.amount > fee &&
                !metadata.incompleteRead && metadata.swapMetadata == null && swap == null
        }

    val canSendAgain: Boolean
        get() {
            // Send has one memo field. Never guess which reference to use or omit a missing one.
            val messages = memos ?: return false
            if (messages.size > 1 || transaction.memoCount > messages.size) return false
            val public = recipient is WalletAddress.Transparent || recipient is WalletAddress.Tex ||
                recipient is WalletAddress.TPQ
            return repeatCandidate && (!public || messages.isEmpty())
        }
}

interface ReloadHandle {
    fun requestReload()
}

// A background poll can settle the payment while the detail observer is offline.
internal fun SwapQuoteStatusData.withCurrentSettlement(saved: TransactionSwapMetadata?): SwapQuoteStatusData {
    val settled = saved?.recordedStatus?.isSettlement == true
    val warning = saved?.recordedStatus == SwapStatus.PROCESSING && saved.payoutUnconfirmed &&
        status !is UnconfirmedPayout
    return if ((settled || warning) && status?.status?.isSettlement == false) {
        SwapQuoteStatusData(isLoading = false, error = error, savedMetadata = saved)
    } else {
        copy(savedMetadata = saved ?: savedMetadata)
    }
}
