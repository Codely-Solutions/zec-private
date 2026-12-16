package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.AccountSelectionReadState
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.repository.AddressBookContactRead
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.observeDisplayContact
import co.electriccoin.zcash.ui.design.util.combine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class GetTransactionDetailByIdUseCase(
    private val transactionRepository: TransactionRepository,
    private val addressBookRepository: AddressBookRepository,
    private val metadataRepository: MetadataRepository,
    private val getSwapStatus: GetSwapStatusUseCase,
    private val accountDataSource: AccountDataSource,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(txId: String, accountKeyId: String? = null): Flow<TransactionDetailRead> =
        accountDataSource.selectedAccountDisplay
            .distinctUntilChangedBy { it.state to it.account?.sdkAccount?.accountUuid }
            .flatMapLatest { (phase, account) ->
                val key = account?.sdkAccount?.accountUuid?.toStorageKeyId()
                when {
                    phase == AccountSelectionReadState.CHECKING -> flowOf(TransactionDetailRead.Loading)
                    phase == AccountSelectionReadState.UNAVAILABLE || account == null ||
                        (accountKeyId != null && accountKeyId != key) -> flowOf(TransactionDetailRead.Unavailable)
                    else -> observeForAccount(txId, account)
                }
            }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeSwapFunding(txId: String, accountKeyId: String, depositAddress: String): Flow<Boolean> =
        accountDataSource.selectedAccount
            .distinctUntilChangedBy { it?.sdkAccount?.accountUuid }
            .flatMapLatest { account ->
                val owner = account?.sdkAccount?.accountUuid
                if (owner == null || owner.toStorageKeyId() != accountKeyId) {
                    flowOf(false)
                } else {
                    transactionRepository.observeTransaction(txId).map { transaction ->
                        transaction != null && transaction.accountUuid == owner &&
                            transaction.recipient == depositAddress
                    }
                }
            }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeForAccount(txId: String, account: WalletAccount): Flow<TransactionDetailRead> =
        channelFlow<TransactionDetailRead> {
            val requestSwipeReloadPipeline = MutableSharedFlow<Unit>()

            val reloadHandle =
                object : ReloadHandle {
                    override fun requestReload() {
                        launch {
                            requestSwipeReloadPipeline.emit(Unit)
                        }
                    }
                }

            val owner = account.sdkAccount.accountUuid
            val scopedTransaction = transactionRepository.observeSelectedTransactions(owner)
                .map { history ->
                    history?.let { items ->
                        LoadedTransaction(items.firstOrNull { it.accountUuid == owner && it.id.txIdString() == txId })
                    }
                }
                .stateIn(this)
            val transactionFlow = scopedTransaction.mapNotNull { it?.transaction }
            launch {
                scopedTransaction.collect { read ->
                    when {
                        read == null -> send(TransactionDetailRead.Loading)
                        read.transaction == null -> send(TransactionDetailRead.Unavailable)
                    }
                }
            }

            val memosFlow: Flow<List<String>?> =
                transactionFlow
                    .mapLatest<Transaction, List<String>?> { transactionRepository.getMemos(it) }
                    .onStart { emit(null) }
                    .distinctUntilChanged()

            val metadataFlow =
                transactionFlow
                    .distinctUntilChangedBy { Triple(it.id, it.recipient, it.accountUuid) }
                    .flatMapLatest {
                        metadataRepository.observeTransactionMetadata(it)
                    }.distinctUntilChanged()

            val contactFlow =
                transactionFlow
                    .map { it.recipient }
                    .distinctUntilChanged()
                    .flatMapLatest { address ->
                        val reads = address?.let(addressBookRepository::observeDisplayContact)
                            ?: flowOf(AddressBookContactRead.Known(null))
                        reads.map { address to it }
                    }.distinctUntilChanged()

            val swapFlow =
                requestSwipeReloadPipeline
                    .onStart { emit(Unit) }
                    .flatMapLatest {
                        kotlinx.coroutines.flow.combine(metadataFlow, scopedTransaction) { metadata, current ->
                            current?.transaction?.recipient?.takeIf { it == metadata.swapMetadata?.depositAddress }
                        }
                            .distinctUntilChanged()
                            .flatMapLatest { depositAddress ->
                                if (depositAddress == null) {
                                    flowOf(null)
                                } else {
                                    getSwapStatus.observeForAccount(depositAddress, account)
                                }
                            }.distinctUntilChanged()
                    }

            val recipientFlow =
                transactionFlow
                    .map { it.recipient }
                    .distinctUntilChanged()
                    .flatMapLatest { address ->
                        flow {
                            emit(address to null)
                            if (address != null) emit(address to transactionRepository.resolveWalletAddress(address))
                        }
                    }

            combine(
                transactionFlow,
                memosFlow,
                metadataFlow,
                contactFlow,
                swapFlow,
                recipientFlow
            ) { transaction, memos, metadata, (contactAddress, contact), swap, (resolvedAddress, recipient) ->
                val known = (contact as? AddressBookContactRead.Known)
                    ?.takeIf { contactAddress == transaction.recipient }
                DetailedTransactionData(
                    transaction = transaction,
                    memos = memos,
                    contact = known?.contact,
                    metadata = metadata,
                    swap = swap,
                    recipient = recipient?.takeIf { resolvedAddress == transaction.recipient },
                    reloadHandle = reloadHandle,
                    isContactKnown = known != null,
                )
            }.collect {
                if (scopedTransaction.value?.transaction === it.transaction) send(TransactionDetailRead.Ready(it))
            }

            awaitClose {
                // do nothing
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

private data class LoadedTransaction(val transaction: Transaction?)

sealed interface TransactionDetailRead {
    data object Loading : TransactionDetailRead
    data object Unavailable : TransactionDetailRead
    data class Ready(val details: DetailedTransactionData) : TransactionDetailRead
}

data class DetailedTransactionData(
    val transaction: Transaction,
    val memos: List<String>?,
    val contact: EnhancedABContact?,
    val metadata: TransactionMetadata,
    val swap: SwapQuoteStatusData?,
    val reloadHandle: ReloadHandle,
    val recipient: WalletAddress?,
    val isContactKnown: Boolean = true,
) {
    val canSendAgain: Boolean
        get() = (transaction as? SendTransaction)?.let { sent ->
            val fee = sent.fee
            sent !is SendTransaction.Pending && (sent !is SendTransaction.Failed || sent.rejection == null) &&
                metadata.swapMetadata == null && swap == null &&
                sent.canRepeatPayment && recipient != null && recipient.address == sent.recipient &&
                fee != null && sent.amount > fee
        } == true
}

interface ReloadHandle {
    fun requestReload()
}

internal class ActivityDetailUnavailableException : IllegalStateException("Activity details are unavailable")
