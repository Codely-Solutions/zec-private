package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.work.MigrationScheduler
import co.electriccoin.zcash.work.PREP_FAST_TRACK_REARM
import co.electriccoin.zcash.work.REARM_FLOOR
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Preserves an existing wake or schedules the next preparation or crossing after a manual submission.
 * If every crossing was sent, the next wake checks mining after the SDK's privacy window.
 */
class ScheduleNextMigrationWindowUseCase(
    private val getMigrationSnapshot: GetMigrationSnapshotUseCase,
    private val migrationScheduler: MigrationScheduler,
) {
    internal suspend fun reconcileAfterSubmission(owner: String, sdk: OrchardMigrationSdk) {
        val version = MigrationScheduler.wakeVersion(owner)
        val delay = maxOf(REARM_FLOOR, sdk.privacySyncBufferDuration())
        migrationScheduler.scheduleSuccessorAndAwait(owner, delay, version, afterManualSubmission = true)
    }

    internal suspend operator fun invoke(owner: String, sdk: OrchardMigrationSdk): Boolean {
        val version = MigrationScheduler.wakeVersion(owner)
        val snapshot = getMigrationSnapshot.read(sdk) ?: return false
        val nextCrossing = snapshot.nextPending?.scheduledAt
        val nextPreparation = snapshot.preparations.filterNot { it.isSent }.minOfOrNull { it.scheduledAt }
        val delay = when {
            nextPreparation != null && (nextCrossing == null || nextPreparation <= nextCrossing) -> {
                val quiet = sdk.privacySyncBufferDuration()
                maxOf(delayUntil(nextPreparation.epochSeconds), quiet, PREP_FAST_TRACK_REARM)
            }
            nextCrossing != null -> delayUntil(nextCrossing.epochSeconds)
            snapshot.isComplete && !snapshot.areAllMined -> sdk.privacySyncBufferDuration()
            else -> null
        }
        if (delay != null) {
            migrationScheduler.scheduleSuccessorAndAwait(owner, delay, version, afterManualSubmission = true)
        }
        return snapshot.areAllMined
    }

    private fun delayUntil(epochSeconds: Long): Duration {
        val remaining = epochSeconds - Clock.System.now().epochSeconds
        return if (remaining <= 0) 0.seconds else remaining.seconds
    }
}
