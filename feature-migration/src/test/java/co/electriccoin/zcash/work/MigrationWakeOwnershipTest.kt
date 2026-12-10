package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.Operation
import androidx.work.WorkManager
import com.google.common.util.concurrent.SettableFuture
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationWakeOwnershipTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun resetWaitsForTagCancellationAndRefusesEveryOldWorkerEffectAfterItCompletes() = runTest {
        val context = mockk<Context> { every { noBackupFilesDir } returns directory.root }
        val acknowledged = SettableFuture.create<Operation.State.SUCCESS>()
        val operation = mockk<Operation> { every { result } returns acknowledged }
        val manager = mockk<WorkManager> {
            every { cancelAllWorkByTag(MigrationWorker::class.java.name) } returns operation
        }
        val oldWallet = assertNotNull(MigrationScheduler.captureWalletWake(context))
        val oldWork = assertNotNull(MigrationScheduler.captureAccountWake(context, "same-account", oldWallet))
        val marker = directory.newFile("wallet-reset-progress")
        marker.writeText("ERASE_SDK")
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val cancelling = async { MigrationScheduler(context).cancelWalletWorkAndWait() }
            runCurrent()
            assertFalse(cancelling.isCompleted)
            assertFalse(MigrationScheduler.whileWalletWorkAvailable(context, oldWork) { error("Old worker effect") })
            acknowledged.set(mockk<Operation.State.SUCCESS>())
            cancelling.await()
            assertTrue(marker.delete())

            assertFalse(MigrationScheduler.whileWalletWorkAvailable(context, oldWork) { error("Old worker effect") })
            val wallet = assertNotNull(MigrationScheduler.captureWalletWake(context))
            val current = assertNotNull(MigrationScheduler.captureAccountWake(context, "same-account", wallet))
            var reached = false
            assertTrue(MigrationScheduler.whileWalletWorkAvailable(context, current) { reached = true })
            assertTrue(reached)
        } finally {
            unmockkObject(WorkManager.Companion)
        }
    }
}
