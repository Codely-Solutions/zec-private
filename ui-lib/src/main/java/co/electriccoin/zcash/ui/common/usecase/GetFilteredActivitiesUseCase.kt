package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.mapper.activityAmount
import co.electriccoin.zcash.ui.common.mapper.activityTicker
import co.electriccoin.zcash.ui.common.mapper.activityTitle
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.isZcashContact
import co.electriccoin.zcash.ui.common.repository.MemoMatches
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepository
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.isPending
import co.electriccoin.zcash.ui.common.repository.paymentRecipientHash
import co.electriccoin.zcash.ui.common.repository.swapTransactionHash
import co.electriccoin.zcash.ui.design.component.ZashiNumberTextFieldParser
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import java.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest

class GetFilteredActivitiesUseCase(
    getActivities: GetActivitiesUseCase,
    transactionFilterRepository: TransactionFilterRepository,
    private val transactionRepository: TransactionRepository,
    private val restoreTimestampDataSource: RestoreTimestampDataSource,
    private val addressBookRepository: AddressBookRepository,
    private val context: Context,
    preferences: StandardPreferenceProvider,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val search: Flow<ActivitySearch?> = transactionFilterRepository.fulltextFilter
        .map { it?.trim()?.takeIf { text -> text.length >= MIN_TEXT_FILTER_LENGTH } }
        .distinctUntilChanged()
        .flatMapLatest { query ->
            if (query == null) {
                flowOf<ActivitySearch?>(null)
            } else {
                combine(
                    transactionRepository.observeTransactionsByMemo(query).onStart { emit(MemoMatches()) },
                    addressBookRepository.contacts.onStart { emit(null) }
                ) { memo, contacts ->
                    val names = contacts?.filter { it.contact.isZcashContact }
                        ?.groupBy { it.address }
                        ?.filterValues { it.size == 1 }
                        ?.mapValues { it.value.single().name }
                    ActivitySearch(query, memo.ids, names, memo.retry)
                }
            }
        }

    private val filtered = combine(getActivities.observe(), transactionFilterRepository.filters) { result, filters ->
        val rows = result.rows
        if (rows.isNullOrEmpty() || filters.isEmpty()) return@combine result
        val restored = if (TransactionFilter.UNREAD in filters) restoreTimestampDataSource.getOrCreate() else null
        result.copy(rows = rows.filter { matchesFilters(it, filters, restored) })
    }

    private val hiddenBalances = flow {
        emitAll(StandardPreferenceKeys.IS_HIDE_BALANCES.observe(preferences()))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    private val result = combine(filtered, search, hiddenBalances) { result, criteria, hidden ->
        val rows = result.rows
        if (rows.isNullOrEmpty() || criteria == null) return@combine result
        var pending = false
        val matches = rows.filter { row ->
            val matched = matchesSearch(row, criteria, hidden)
            if (!matched && !pending && row is ActivityData.ByTransaction) {
                pending = (criteria.names == null && row.transaction.recipient != null) ||
                    (criteria.memos == null && row.transaction.memoCount > 0)
            }
            matched
        }
        val retry = criteria.retry?.takeIf {
            rows.any { it is ActivityData.ByTransaction && it.transaction.memoCount > 0 }
        }
        // A stopped memo lookup needs an explicit retry, even when contacts are still loading.
        result.copy(
            rows = matches,
            searchPending = pending && retry == null,
            retryMemoSearch = retry,
            searchRestricted = hidden && matches.isEmpty(),
        )
    }.distinctUntilChanged().flowOn(Dispatchers.Default).transformLatest { result ->
        if (result.searchPending) {
            // Keep known matches visible while slower lookups finish.
            emit(if (result.rows.isNullOrEmpty()) ActivityResults(null) else result.copy(searchPending = false))
            delay(SEARCH_PROGRESS_DELAY_MS)
        }
        emit(result)
    }

    fun observe(): Flow<ActivityResults> = result

    private fun matchesFilters(row: ActivityData, filters: List<TransactionFilter>, restored: Instant?): Boolean {
        val tx = row as? ActivityData.ByTransaction
        return matchesType(tx, filters) && filters.all {
            when (it) {
                TransactionFilter.PENDING -> row.isPendingActivity()
                TransactionFilter.MEMOS -> (tx?.transaction?.memoCount ?: 0) > 0
                TransactionFilter.UNREAD -> tx != null && restored != null && tx.isUnread(restored)
                TransactionFilter.BOOKMARKED -> tx?.metadata?.isBookmarked == true
                TransactionFilter.NOTES -> tx?.metadata?.note != null
                else -> true
            }
        }
    }

    private fun ActivityData.isPendingActivity(): Boolean = when (this) {
        is ActivityData.BySwap -> swap.isOpen(swap.status)
        is ActivityData.ByTransaction -> {
            val swap = metadata.swapMetadata
            if (swap != null && transaction is SendTransaction) {
                swap.isOpen(swap.outgoingStatus(transaction))
            } else {
                transaction.isPending
            }
        }
    }

    private fun TransactionSwapMetadata.isOpen(displayed: SwapStatus) =
        !displayed.isTerminal && !(displayed == SwapStatus.PENDING && fundingNotSubmitted)

    private fun matchesType(tx: ActivityData.ByTransaction?, filters: List<TransactionFilter>): Boolean =
        filters.none { it in TRANSACTION_TYPES } || filters.any {
            when (it) {
                TransactionFilter.SENT -> tx?.transaction is SendTransaction
                TransactionFilter.RECEIVED -> tx?.transaction is ReceiveTransaction
                TransactionFilter.SWAP -> tx == null || tx.metadata.swapMetadata != null
                else -> false
            }
        }

    private fun TransactionSwapMetadata.matchesSwap(
        search: ActivitySearch,
        hidden: Boolean,
        funding: SendTransaction? = null
    ): Boolean {
        val query = search.query
        if (depositAddress.contains(query, true) || destination.tokenTicker.equals(query, true)) return true
        val displayed = if (funding == null) status else outgoingStatus(funding)
        return (!hidden && search.matchesSwapReference(this)) ||
            origin.tokenTicker.equals(query, true) ||
            activityTitle(displayed).getString(context).contains(query, true)
    }

    private fun matchesSearch(row: ActivityData, search: ActivitySearch, hidden: Boolean): Boolean {
        val text = search.query
        val matches = when (row) {
            is ActivityData.BySwap -> row.swap.matchesSwap(search, hidden)
            is ActivityData.ByTransaction -> {
                val address = row.transaction.recipient
                row.transaction.id in search.memos.orEmpty() ||
                    (search.possibleId && row.transaction.id.txIdString().contains(text, true)) ||
                    address?.contains(text, true) == true ||
                    address?.let { search.names?.get(it) }?.contains(text, true) == true ||
                    row.metadata.note?.contains(text, true) == true ||
                    (row.metadata.swapMetadata?.matchesSwap(search, hidden, row.transaction as? SendTransaction)
                        ?: row.activityTitle().getString(context).contains(text, true))
            }
        }
        return matches || row.matchesDisplayedAmount(search, hidden)
    }

    private fun ActivityData.matchesDisplayedAmount(search: ActivitySearch, hidden: Boolean): Boolean {
        if (hidden) return activityTicker().contains(search.query, true)
        val amount = activityAmount().getString(context)
        if (amount.contains(search.query, true)) return true
        return amount.replace(",", "").contains(search.amountQuery, true)
    }
}

private val TRANSACTION_TYPES = setOf(TransactionFilter.SENT, TransactionFilter.RECEIVED, TransactionFilter.SWAP)

data class ActivityResults(
    val rows: List<ActivityData>?,
    val retryMemoSearch: (() -> Unit)? = null,
    val searchPending: Boolean = false,
    val retryHistory: (() -> Unit)? = null,
    val searchRestricted: Boolean = false,
)


private data class ActivitySearch(
    val query: String,
    val memos: Set<TransactionId>?,
    val names: Map<String, String>?,
    val retry: (() -> Unit)?,
) {
    // Match the amount field’s decimal conventions without changing memo, address or ID searches.
    val amountQuery by lazy {
        if (',' in query && query.last() in '0'..'9' && query.all { it in "0123456789., \u00A0\u202F" }) {
            ZashiNumberTextFieldParser.normalizeInput(query)
        } else query
    }

    private val addressHash by lazy { paymentRecipientHash(query) }

    private val transactionHash by lazy { swapTransactionHash(query) }

    fun matchesSwapReference(swap: TransactionSwapMetadata) =
        addressHash == swap.approvedRecipientHash || addressHash == swap.approvedRefundHash ||
            transactionHash in swap.reportedIdHashes

    val possibleId = query.length >= MIN_ID_FRAGMENT && query.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}

private const val SEARCH_PROGRESS_DELAY_MS = 2_000L
private const val MIN_ID_FRAGMENT = 8
const val MIN_TEXT_FILTER_LENGTH = 3
