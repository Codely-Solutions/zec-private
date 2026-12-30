package co.electriccoin.zcash.work

import android.content.Context
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
import cash.z.ecc.android.sdk.MigrationAdvanceStep
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProvider
import java.time.Instant
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.model.migration.sim.MigrationSimDriver
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

class MigrationBroadcastRoutingTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun torBroadcastKeepsProgressWithoutAnExactLookupOnTheWalletRoute() = runBroadcast(false)

    @Test
    fun syncDuringReservationDefersTheCrossing() = runBroadcast(true)

    private fun runBroadcast(syncDuringReservation: Boolean) = runTest {
        val owner = "migration-account"
        val transferId = 10L
        val next = 11L
        val driver = MigrationSimDriver().apply {
            seedPlan(
                preparations = emptyList(),
                transfers = listOf(
                    MigrationSimDriver.SimTransfer(id = transferId, scheduledHeight = 30, anchorBoundary = 20),
                    MigrationSimDriver.SimTransfer(id = next, scheduledHeight = 35, anchorBoundary = 25),
                ),
                startTip = 40,
            )
        }
        val sdk = spyk(driver.sdk)
        sdk.finalizeReadyTransfers()
        val walletSync = mockk<Synchronizer>(relaxed = true) {
            every { status } returns MutableStateFlow(Synchronizer.Status.SYNCED)
        }
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns MutableStateFlow(walletSync)
            every { matchesSynchronizerSnapshot(walletSync) } returns true
            coEvery { getSynchronizerOrNull() } returns walletSync
        }
        val activity = object : LastNetworkActivityStorageProvider {
            var stamp: Instant? = null
            override var latestSync: Instant? = null
            override suspend fun stampNow() = rememberSync()
            override fun rememberSync() {
                latestSync = Instant.now()
            }
            override suspend fun recordCrossing(at: Instant) {
                stamp = at
                if (syncDuringReservation) rememberSync()
            }
            override suspend fun get(): Instant? = listOfNotNull(stamp, latestSync).maxOrNull()
        }
        fun newDrive() = MigrationDriveOnce(
            applicationContext = mockk<Context>(relaxed = true) {
                every { noBackupFilesDir } returns directory.root
            },
            migrationNotifier = mockk(relaxed = true),
            isMigrationTorEnabledStorageProvider = mockk {
                coEvery { this@mockk.get(owner) } returns true
            },
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            synchronizerProvider = provider,
            lastNetworkActivity = activity,
            applicationStateProvider = mockk(relaxed = true),
            migrationUpgradeNotice = mockk(relaxed = true),
        )

        assertIs<DriveOnceResult.ReArmed>(newDrive().run(sdk, owner, driveByLiveLoop = true))
        if (syncDuringReservation) {
            assertTrue(activity.latestSync != null)
            assertTrue(sdk.txById(transferId)?.sent == false)
            coVerify(exactly = 0) { sdk.executeNextPendingTransfer(any(), useEstimatedTip = true) }
            return@runTest
        }
        assertTrue(sdk.txById(transferId)?.sent == true)
        assertTrue(assertIs<MigrationAdvanceStep.Broadcast>(sdk.nextStep()?.step).transferId == next)
        assertIs<DriveOnceResult.ReArmed>(newDrive().run(sdk, owner, driveByLiveLoop = true))
        assertTrue(sdk.txById(next)?.sent == false)
        coVerify(exactly = 1) {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
        }
        verify(exactly = 0) { walletSync.enhanceTransaction(any()) }
    }
}
