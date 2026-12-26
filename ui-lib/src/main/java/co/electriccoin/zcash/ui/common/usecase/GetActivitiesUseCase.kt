package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZoneId

class GetActivitiesUseCase(
    private val transactionRepository: TransactionRepository,
    private val metadataRepository: MetadataRepository,
) {
    fun observe(): Flow<List<ActivityData>?> =
        combine(transactionRepository.transactions, metadataRepository.observeActivityMetadata()) { rows, snapshot ->
            if (rows == null || snapshot == null || rows.any { it.accountUuid != snapshot.owner.accountUuid }) {
                null
            } else {
                val transactions = rows.map { ActivityData.ByTransaction(it, snapshot.lookup(it)) }
                val swaps = snapshot.swaps
                val linkedDeposits = transactions.mapNotNullTo(mutableSetOf()) {
                    it.metadata.swapMetadata?.depositAddress ?: it.transaction.recipient
                }
                val standalone = swaps.filter { swap ->
                    swap.destination is ZecSimpleSwapAsset ||
                        swap.hasFundingReservation && swap.depositAddress !in linkedDeposits
                }
                transactions
                    .sortedWith(
                        compareByDescending<ActivityData.ByTransaction> { it.timestamp }
                            .thenByDescending { it.transaction.id.txIdString() }
                    ) + standalone.map { ActivityData.BySwap(it) }
            }
        }.map {
            val endOfDay =
                LocalDateTime
                    .of(LocalDate.now(), LocalTime.MAX)
                    .toInstant(ZoneOffset.UTC)

            it?.sortedByDescending { activity ->
                when (activity) {
                    is ActivityData.ByTransaction -> activity.transaction.timestamp ?: endOfDay
                    is ActivityData.BySwap -> activity.swap.lastUpdated
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

sealed interface ActivityData {
    val timestamp: Instant?

    data class ByTransaction(
        val transaction: Transaction,
        val metadata: TransactionMetadata
    ) : ActivityData {
        override val timestamp = transaction.timestamp

        fun isUnread(restored: Instant): Boolean {
            val zone = ZoneId.systemDefault()
            val date = timestamp?.atZone(zone)?.toLocalDate() ?: LocalDate.now(zone)
            return transaction.memoCount > 0 && !metadata.isRead && date >= restored.atZone(zone).toLocalDate()
        }
    }

    data class BySwap(
        val swap: TransactionSwapMetadata
    ) : ActivityData {
        override val timestamp = swap.lastUpdated
    }
}
