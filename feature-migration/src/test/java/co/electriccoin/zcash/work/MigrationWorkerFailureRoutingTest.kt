package co.electriccoin.zcash.work

import cash.z.ecc.android.sdk.TransferResult
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationSnapshot
import co.electriccoin.zcash.ui.common.model.migration.LiveMigrationTransfer
import co.electriccoin.zcash.ui.common.provider.MigrationNotifier
import co.electriccoin.zcash.ui.common.provider.PendingMigrationTorFailureStorageProvider
import io.mockk.confirmVerified
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

private fun liveTransfer(index: Int, isSent: Boolean) =
    LiveMigrationTransfer(
        id = 10L + index,
        index = index,
        amountZatoshi = 1_000_000L,
        scheduledHeight = 1_000L + index,
        scheduledAt = kotlin.time.Instant.fromEpochSeconds(index * 600L),
        isSent = isSent,
        isProved = true,
        action = null,
        blocker = null,
        expiryAt = null,
        minedHeight = null,
    )

class MigrationWorkerFailureRoutingTest {
    private val owner = "migration-account"
    private val notifier = mockk<MigrationNotifier>(relaxed = true)
    private val markers = mockk<PendingMigrationTorFailureStorageProvider>(relaxed = true)
    private val drive = MigrationDriveOnce(
        mockk(), notifier, mockk(), markers, mockk(), mockk(), mockk(), mockk(),
    )
    private val network = TransferResult.NetworkError(retryable = false, isTorFailure = false)
    private val tor = TransferResult.NetworkError(retryable = false, isTorFailure = true)

    private fun snapshot(firstSent: Boolean) = LiveMigrationSnapshot(
        transfers = listOf(liveTransfer(0, isSent = firstSent), liveTransfer(1, isSent = false)),
        preparations = emptyList(),
        tipHeight = 1_000L,
    )

    @Test
    fun torFailurePersistsRecoveryAndAlertsEvenWithoutASnapshot() = runTest {
        drive.notifyNetworkFailure(owner, tor, snapshot(false))
        drive.notifyNetworkFailure(owner, tor, null)
        coVerify(exactly = 2) { markers.store(owner, true) }
        verify(exactly = 2) { notifier.notifyMigrationTorFailure(owner) }
        verify(exactly = 0) { notifier.notifyManualConfirmationRequired(any(), any(), any()) }
    }

    @Test
    fun networkFailureIdentifiesOnlyAKnownPendingTransfer() = runTest {
        drive.notifyNetworkFailure(owner, network, null)
        confirmVerified(notifier)
        drive.notifyNetworkFailure(owner, network, snapshot(false))
        drive.notifyNetworkFailure(owner, network, snapshot(true))
        verify(exactly = 1) { notifier.notifyManualConfirmationRequired(owner, 1, 2) }
        verify(exactly = 1) { notifier.notifyManualConfirmationRequired(owner, 2, 2) }
        verify(exactly = 0) { notifier.notifyMigrationTorFailure(any()) }
        confirmVerified(markers)
    }
}
