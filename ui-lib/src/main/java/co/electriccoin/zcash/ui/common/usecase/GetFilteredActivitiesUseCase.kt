package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import cash.z.ecc.android.sdk.model.TransactionId
import co.electriccoin.zcash.ui.common.datasource.RestoreTimestampDataSource
import co.electriccoin.zcash.ui.common.datasource.getForActivity
import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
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
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant

@Suppress("TooManyFunctions")
internal data class FilteredActivities(
    val activities: List<ActivityData>,
    val unreadFilterApplied: Boolean = false,
    val unreadCutoff: Instant? = null,
)

class GetFilteredActivitiesUseCase(
    getActivities: GetActivitiesUseCase,
    transactionFilterRepository: TransactionFilterRepository,
    private val transactionRepository: TransactionRepository,
    private val restoreTimestampDataSource: RestoreTimestampDataSource,
    addressBookRepository: AddressBookRepository,
    private val context: Context,
) {
    private val activities = getActivities.observe()

    private val contactsByAddress = addressBookRepository.contacts
        .map { contacts -> contacts.orEmpty().asReversed().associateBy(EnhancedABContact::address) }
        .onStart { emit(emptyMap()) }

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    private val transactionsFilteredByFulltext: Flow<List<ActivityData>?> =
        channelFlow {
            val activityRows = activities.stateIn(this)

            launch {
                transactionFilterRepository
                    .fulltextFilter
                    .map { it?.trim() }
                    .distinctUntilChanged()
                    .flatMapLatest { fulltextFilter ->
                        flow {
                            emitAll(
                                if (fulltextFilter == null || fulltextFilter.length < MIN_TEXT_FILTER_LENGTH) {
                                    activityRows
                                } else {
                                    searchActivities(activityRows, fulltextFilter)
                                }
                            )
                        }
                    }.distinctUntilChanged()
                    .collect { send(it) }
            }

            awaitClose {
                // do nothing
            }
        }.flowOn(Dispatchers.Default)

    @OptIn(ExperimentalCoroutinesApi::class)
    private val result: Flow<FilteredActivities?> =
        channelFlow {
            val transactionsFilteredByFulltext = transactionsFilteredByFulltext.stateIn(this)
            launch {
                transactionFilterRepository.filters
                    .flatMapLatest { filters ->
                        flow {
                            emitAll(
                                transactionsFilteredByFulltext
                                    .mapLatest { transactions ->
                                        transactions?.let { filterActivities(filters, it) }
                                    }
                            )
                        }
                    }.collect {
                        send(it)
                    }
            }
            awaitClose {
                // do nothing
            }
        }.distinctUntilChanged()
            .flowOn(Dispatchers.Default)

    internal fun observe(): Flow<FilteredActivities?> = result

    private fun searchActivities(
        activityRows: Flow<List<ActivityData>?>,
        query: String,
    ): Flow<List<ActivityData>?> =
        combine(activityRows, transactionRepository.observeTransactionsByMemo(query), contactsByAddress) {
            rows, memoTxIds, contacts ->
            rows?.filter { activity ->
                hasMemoInFilteredIds(memoTxIds, activity) ||
                    hasContactInAddressBookWithFulltext(activity, query, contacts) ||
                    hasAddressWithFulltext(activity, query) ||
                    hasNotesWithFulltext(activity, query) ||
                    hasAmountWithFulltext(activity, query)
            }
        }

    private suspend fun filterActivities(
        filters: List<TransactionFilter>,
        activities: List<ActivityData>,
    ): FilteredActivities {
        val unreadApplied = TransactionFilter.UNREAD in filters
        val cutoff = if (unreadApplied && activities.isNotEmpty()) restoreTimestampDataSource.getForActivity() else null
        val filtered = activities.asSequence()
            .filter { filterBySentReceivedSwap(filters, it) }
            .filter { filterByGeneralFilters(filters, it, cutoff) }
            .toList()
        return FilteredActivities(filtered, unreadApplied, cutoff)
    }

    private fun filterByGeneralFilters(
        filters: List<TransactionFilter>,
        activity: ActivityData,
        restoreTimestamp: Instant?,
    ): Boolean {
        val memoPass =
            if (filters.contains(TransactionFilter.MEMOS)) {
                when (activity) {
                    is ActivityData.BySwap -> false
                    is ActivityData.ByTransaction -> activity.transaction.memoCount > 0
                }
            } else {
                true
            }
        val unreadPass = TransactionFilter.UNREAD !in filters ||
            (activity is ActivityData.ByTransaction && activity.isUnread(restoreTimestamp))
        val bookmarkPass = TransactionFilter.BOOKMARKED !in filters ||
            (activity is ActivityData.ByTransaction && activity.metadata.isBookmarked)
        val notesPass = TransactionFilter.NOTES !in filters ||
            (activity is ActivityData.ByTransaction && activity.metadata.note != null)
        return memoPass && unreadPass && bookmarkPass && notesPass
    }

    @Suppress("CyclomaticComplexMethod")
    private fun filterBySentReceivedSwap(
        filters: List<TransactionFilter>,
        activity: ActivityData
    ): Boolean =
        if (TransactionFilter.SENT in filters ||
            TransactionFilter.RECEIVED in filters ||
            TransactionFilter.SWAP in filters
        ) {
            when {
                TransactionFilter.SENT in filters &&
                    when (activity) {
                        is ActivityData.BySwap -> false
                        is ActivityData.ByTransaction -> activity.transaction is SendTransaction
                    } -> true

                TransactionFilter.RECEIVED in filters &&
                    when (activity) {
                        is ActivityData.BySwap -> false
                        is ActivityData.ByTransaction -> activity.transaction is ReceiveTransaction
                    } -> true

                TransactionFilter.SWAP in filters &&
                    when (activity) {
                        is ActivityData.BySwap -> true
                        is ActivityData.ByTransaction -> activity.metadata.swapMetadata != null
                    } -> true

                else -> false
            }
        } else {
            true
        }

    private fun hasNotesWithFulltext(
        activity: ActivityData,
        fulltextFilter: String
    ): Boolean {
        if (activity !is ActivityData.ByTransaction) return false

        return activity.metadata.note
            ?.contains(
                fulltextFilter,
                ignoreCase = true
            )
            ?: false
    }

    private fun hasAmountWithFulltext(activity: ActivityData, fulltextFilter: String): Boolean =
        when (activity) {
            is ActivityData.BySwap -> {
                val text =
                    (stringResByNumber(activity.swap.amountOutFormatted) +
                        stringRes(" ${activity.swap.destination.tokenTicker}"))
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

    private fun hasAddressWithFulltext(transaction: ActivityData, fulltextFilter: String): Boolean =
        when (transaction) {
            is ActivityData.BySwap -> {
                transaction.swap.depositAddress
                    .contains(fulltextFilter, true)
            }

            is ActivityData.ByTransaction -> {
                transaction.transaction.recipient
                    ?.contains(fulltextFilter, ignoreCase = true) ?: false
            }
        }

    private fun hasContactInAddressBookWithFulltext(
        activity: ActivityData,
        query: String,
        contacts: Map<String, EnhancedABContact>,
    ): Boolean {
        val address = (activity as? ActivityData.ByTransaction)?.transaction?.recipient ?: return false
        return contacts[address]?.name?.contains(query, ignoreCase = true) == true
    }

    private fun hasMemoInFilteredIds(memoTxIds: List<TransactionId>?, activity: ActivityData): Boolean {
        if (activity !is ActivityData.ByTransaction) return false
        return memoTxIds?.contains(activity.transaction.id) ?: false
    }
}

const val MIN_TEXT_FILTER_LENGTH = 3
