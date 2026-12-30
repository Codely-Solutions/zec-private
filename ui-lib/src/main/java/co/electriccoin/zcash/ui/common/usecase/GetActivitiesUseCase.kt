package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.ZecSimpleSwapAsset
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.isPending
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class GetActivitiesUseCase(
    private val transactionRepository: TransactionRepository,
    private val metadataRepository: MetadataRepository,
) {
    fun observe(): Flow<ActivityResults> =
        combine(transactionRepository.transactions, metadataRepository.observeActivityMetadata()) { rows, snapshot ->
            if (rows == null || snapshot == null || rows.any { it.accountUuid != snapshot.owner.accountUuid }) {
                ActivityResults(null)
            } else {
                val transactions = rows.map {
                    ActivityData.ByTransaction(it, snapshot.lookup(it), snapshot.hasReadHistory)
                }
                val swaps = snapshot.swaps
                val linkedDeposits = transactions.mapNotNullTo(mutableSetOf()) {
                    it.metadata.swapMetadata?.depositAddress ?: it.transaction.recipient
                }
                val standalone = swaps.filter { swap ->
                    swap.destination is ZecSimpleSwapAsset ||
                        swap.hasFundingReservation && swap.depositAddress !in linkedDeposits
                }
                val all = (transactions + standalone.map { ActivityData.BySwap(it) }).sortedWith(ACTIVITY_ORDER)
                ActivityResults(all, retryHistory = snapshot.retryHistory)
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

// Unmined payments have no block time. Keep them visible on Home regardless of the device time zone.
private val ACTIVITY_ORDER = compareByDescending<ActivityData> { it.timestamp ?: Instant.MAX }
    .thenByDescending { it.timestamp == null && it is ActivityData.ByTransaction && it.transaction.isPending }
    .thenByDescending { (it as? ActivityData.ByTransaction)?.transaction?.id?.txIdString() }

sealed interface ActivityData {
    val timestamp: Instant?

    data class ByTransaction(
        val transaction: Transaction,
        val metadata: TransactionMetadata,
        private val hasReadHistory: Boolean = true,
    ) : ActivityData {
        override val timestamp = transaction.timestamp

        fun isUnread(restored: Instant): Boolean {
            if (!hasReadHistory) return false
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
