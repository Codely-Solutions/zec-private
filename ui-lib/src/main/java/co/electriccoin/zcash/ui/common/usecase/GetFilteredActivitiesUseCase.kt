package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepository
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.design.util.TickerLocation.HIDDEN
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import java.time.Instant

class GetFilteredActivitiesUseCase(
    getActivities: GetActivitiesUseCase,
    transactionFilterRepository: TransactionFilterRepository,
    private val transactionRepository: TransactionRepository,
    private val restoreTimestampDataSource: RestoreTimestampDataSource,
    private val addressBookRepository: AddressBookRepository,
    private val context: Context,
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
                    transactionRepository.observeTransactionsByMemo(query),
                    addressBookRepository.contacts.onStart { emit(null) }
                ) { ids, contacts ->
                    val names = contacts?.asReversed()?.associate { it.address to it.name }
                    ActivitySearch(query, ids.orEmpty().toSet(), names)
                }
            }
        }

    private val filtered = combine(getActivities.observe(), transactionFilterRepository.filters) { rows, filters ->
        if (rows.isNullOrEmpty() || filters.isEmpty()) return@combine rows
        val restored = if (TransactionFilter.UNREAD in filters) restoreTimestampDataSource.getOrCreate() else null
        rows.filter { matchesFilters(it, filters, restored) }
    }

    private val result = combine(filtered, search) { rows, criteria ->
        if (rows.isNullOrEmpty() || criteria == null) return@combine rows
        val matches = rows.filter { matchesSearch(it, criteria) }
        // Delayed contact names can add results. Never hide a known match while waiting for them.
        if (matches.isEmpty() && criteria.names == null && rows.any { it.hasRecipient() }) null else matches
    }.distinctUntilChanged().flowOn(Dispatchers.Default)

    private fun ActivityData.hasRecipient() = this is ActivityData.ByTransaction && transaction.recipient != null

    fun observe(): Flow<List<ActivityData>?> = result

    private fun matchesFilters(row: ActivityData, filters: List<TransactionFilter>, restored: Instant?): Boolean {
        val tx = row as? ActivityData.ByTransaction
        return matchesType(tx, filters) && filters.all {
            when (it) {
                TransactionFilter.MEMOS -> (tx?.transaction?.memoCount ?: 0) > 0
                TransactionFilter.UNREAD -> tx != null && restored != null && tx.isUnread(restored)
                TransactionFilter.BOOKMARKED -> tx?.metadata?.isBookmarked == true
                TransactionFilter.NOTES -> tx?.metadata?.note != null
                else -> true
            }
        }
    }

    private fun matchesType(tx: ActivityData.ByTransaction?, filters: List<TransactionFilter>): Boolean =
        filters.none { it in TRANSACTION_TYPES } || filters.any {
            when (it) {
                TransactionFilter.SENT -> tx?.transaction is SendTransaction
                TransactionFilter.RECEIVED -> tx?.transaction is ReceiveTransaction
                TransactionFilter.SWAP -> tx == null || tx.metadata.swapMetadata != null
                else -> false
            }
        }

    private fun matchesSearch(row: ActivityData, search: ActivitySearch): Boolean {
        val text = search.query
        val matches = when (row) {
            is ActivityData.BySwap -> row.swap.depositAddress.contains(text, true)
            is ActivityData.ByTransaction -> {
                val address = row.transaction.recipient
                row.transaction.id in search.memos ||
                    address?.contains(text, true) == true ||
                    address?.let { search.names?.get(it) }?.contains(text, true) == true ||
                    row.metadata.note?.contains(text, true) == true
            }
        }
        return matches || hasAmountWithFulltext(row, text)
    }

    private fun hasAmountWithFulltext(activity: ActivityData, fulltextFilter: String): Boolean =
        when (activity) {
            is ActivityData.BySwap -> {
                val text =
                    (stringResByNumber(activity.swap.amountOutFormatted) + stringRes(" ZEC"))
                        .getString(context)
                text.contains(fulltextFilter, ignoreCase = true)
            }

            is ActivityData.ByTransaction -> {
                val text =
                    if (activity.transaction is SendTransaction &&
                        (
                            activity.metadata.swapMetadata == null ||
                                activity.metadata.swapMetadata
                                    .destination !is ZecSimpleSwapAsset
                        )
                    ) {
                        (
                            stringRes("- ") +
                                stringRes(activity.transaction.amount, HIDDEN) + stringRes(" ZEC")
                        ).getString(context)
                    } else {
                        (stringRes(activity.transaction.amount, HIDDEN) + stringRes(" ZEC"))
                            .getString(context)
                    }
                text.contains(fulltextFilter, ignoreCase = true)
            }
        }
}

private val TRANSACTION_TYPES = setOf(TransactionFilter.SENT, TransactionFilter.RECEIVED, TransactionFilter.SWAP)

private data class ActivitySearch(
    val query: String,
    val memos: Set<TransactionId>,
    val names: Map<String, String>?,
)

const val MIN_TEXT_FILTER_LENGTH = 3
