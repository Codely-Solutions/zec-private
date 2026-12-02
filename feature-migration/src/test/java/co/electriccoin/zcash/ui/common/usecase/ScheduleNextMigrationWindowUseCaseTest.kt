package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.OrchardMigrationSdk
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationPreparation
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.work.MigrationScheduler
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

class ScheduleNextMigrationWindowUseCaseTest {
    @Test
    fun aRemainingPreparationSchedulesBeforeTheCrossingWithTheSameOwnersQuietWindow() = runTest {
        val owner = "preparation-fixture"
        val now = Clock.System.now()
        val preparation = mockk<LiveMigrationPreparation> {
            every { isSent } returns false
            every { scheduledAt } returns now - 1.seconds
        }
        val crossing = mockk<LiveMigrationTransfer> {
            every { isSent } returns false
            every { scheduledAt } returns now + 1.hours
            every { minedHeight } returns null
        }
        val sdk = mockk<OrchardMigrationSdk> { coEvery { privacySyncBufferDuration() } returns 15.seconds }
        val snapshots = mockk<GetMigrationSnapshotUseCase> {
            coEvery { read(sdk) } returns LiveMigrationSnapshot(listOf(crossing), listOf(preparation), 50)
        }
        val scheduler = mockk<MigrationScheduler>(relaxUnitFun = true)
        ScheduleNextMigrationWindowUseCase(snapshots, scheduler)(owner, sdk)
        coVerify(exactly = 1) {
            scheduler.scheduleSuccessorAndAwait(owner, 15.seconds, any(), afterManualSubmission = true)
        }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any(), any()) }
    }

    @Test
    fun theLastUnminedTransferKeepsAnOwnedCompletionWake() = runTest {
        val owner = "completion-fixture"
        val unmined = mockk<LiveMigrationTransfer> {
            every { isSent } returns true
            every { minedHeight } returns null
        }
        val sdk = mockk<OrchardMigrationSdk> { coEvery { privacySyncBufferDuration() } returns 15.seconds }
        val snapshots = mockk<GetMigrationSnapshotUseCase> {
            coEvery { read(sdk) } returns LiveMigrationSnapshot(listOf(unmined), emptyList(), 50)
        }
        val scheduler = mockk<MigrationScheduler>(relaxUnitFun = true)
        ScheduleNextMigrationWindowUseCase(snapshots, scheduler)(owner, sdk)
        coVerify(exactly = 1) {
            scheduler.scheduleSuccessorAndAwait(owner, 15.seconds, any(), afterManualSubmission = true)
        }
        coVerify(exactly = 0) { scheduler.scheduleAndAwait(any(), any(), any()) }
    }

    @Test
    fun reconciliationUsesAnOwnedWakeEvenWhenTheSnapshotCannotBeRead() = runTest {
        val owner = "reconciliation-fixture"
        val sdk = mockk<OrchardMigrationSdk> { coEvery { privacySyncBufferDuration() } returns 15.seconds }
        val scheduler = mockk<MigrationScheduler>(relaxUnitFun = true)
        val snapshots = mockk<GetMigrationSnapshotUseCase>()

        ScheduleNextMigrationWindowUseCase(snapshots, scheduler).reconcileAfterSubmission(owner, sdk)

        coVerify(exactly = 1) {
            scheduler.scheduleSuccessorAndAwait(owner, 60.seconds, any(), afterManualSubmission = true)
        }
        coVerify(exactly = 0) { snapshots.read(any()) }
    }
}
