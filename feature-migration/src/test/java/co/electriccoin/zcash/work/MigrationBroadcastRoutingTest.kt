package co.electriccoin.zcash.work

import android.content.Context
import cash.z.ecc.android.sdk.NetworkPrivacyOptions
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
    fun torBroadcastKeepsProgressWithoutAnExactLookupOnTheWalletRoute() = runTest {
        val owner = "migration-account"
        val transferId = 10L
        val driver = MigrationSimDriver().apply {
            seedPlan(
                preparations = emptyList(),
                transfers = listOf(
                    MigrationSimDriver.SimTransfer(id = transferId, scheduledHeight = 30, anchorBoundary = 20),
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
            coEvery { getSynchronizerOrNull() } returns walletSync
        }
        val drive = MigrationDriveOnce(
            applicationContext = mockk<Context>(relaxed = true) {
                every { noBackupFilesDir } returns directory.root
            },
            migrationNotifier = mockk(relaxed = true),
            isMigrationTorEnabledStorageProvider = mockk {
                coEvery { this@mockk.get(owner) } returns true
            },
            pendingMigrationTorFailureStorageProvider = mockk(relaxed = true),
            synchronizerProvider = provider,
            lastNetworkActivity = mockk {
                coEvery { this@mockk.get() } returns null
            },
            applicationStateProvider = mockk(relaxed = true),
            migrationUpgradeNotice = mockk(relaxed = true),
        )

        assertIs<DriveOnceResult.ReArmed>(drive.run(sdk, owner, driveByLiveLoop = true))
        assertTrue(sdk.txById(transferId)?.sent == true)
        coVerify(exactly = 1) {
            sdk.executeNextPendingTransfer(NetworkPrivacyOptions(useTor = true), useEstimatedTip = true)
        }
        verify(exactly = 0) { walletSync.enhanceTransaction(any()) }
    }
}
