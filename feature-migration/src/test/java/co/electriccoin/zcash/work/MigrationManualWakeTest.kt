package co.electriccoin.zcash.work

import android.content.Context
import android.content.SharedPreferences
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.Operation
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.SettableFuture
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.time.Duration.Companion.seconds

@OptIn(ExperimentalCoroutinesApi::class)
class MigrationManualWakeTest {
    @Test
    fun manualSubmissionLeavesOneDurableWakeWhileThePreviousWorkerFinishes() = runTest {
        val owner = "manual-preparation-wake"
        val workId = MigrationScheduler.workId(owner)
        val directory = Files.createTempDirectory("zec-migration-wake")
        val preferences = mockk<SharedPreferences>(relaxed = true)
        val context = mockk<Context> {
            every { noBackupFilesDir } returns directory.toFile()
            every { getSharedPreferences("migration_worker_heartbeat", Context.MODE_PRIVATE) } returns preferences
            every { getSystemService(Context.ALARM_SERVICE) } returns null
        }
        val running = mockk<WorkInfo> { every { state } returns WorkInfo.State.RUNNING }
        var work = listOf(running)
        val request = slot<OneTimeWorkRequest>()
        val acknowledgment = SettableFuture.create<Operation.State.SUCCESS>()
        val action = mockk<Operation> { every { result } returns acknowledgment }
        val manager = mockk<WorkManager> {
            every { getWorkInfosForUniqueWork(workId) } answers { Futures.immediateFuture(work) }
            every {
                enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND_OR_REPLACE, capture(request))
            } returns action
        }
        mockkObject(WorkManager.Companion)
        try {
            every { WorkManager.getInstance(context) } returns manager
            val scheduler = MigrationScheduler(context)
            val version = MigrationScheduler.wakeVersion(owner)
            val manual = async {
                scheduler.scheduleSuccessorAndAwait(owner, 15.seconds, version, afterManualSubmission = true)
            }
            runCurrent()
            val previous = async { scheduler.scheduleSuccessorAndAwait(owner, 30.seconds, version) }
            runCurrent()

            assertFalse(manual.isCompleted)
            assertFalse(previous.isCompleted)
            verify(exactly = 1) { manager.getWorkInfosForUniqueWork(workId) }
            val blocked = mockk<WorkInfo> {
                every { state } returns WorkInfo.State.BLOCKED
                every { id } returns request.captured.id
                every { runAttemptCount } returns 0
                every { initialDelayMillis } returns 15_000L
            }
            work = listOf(running, blocked)
            acknowledgment.set(Operation.SUCCESS)
            manual.await()
            previous.await()
            val queued = mockk<WorkInfo> {
                every { state } returns WorkInfo.State.ENQUEUED
                every { id } returns request.captured.id
                every { runAttemptCount } returns 0
                every { nextScheduleTimeMillis } returns System.currentTimeMillis() + 15_000L
            }
            work = listOf(queued)
            scheduler.scheduleSuccessorAndAwait(owner, 15.seconds, version, afterManualSubmission = true)

            verify(exactly = 3) { manager.getWorkInfosForUniqueWork(workId) }
            verify(exactly = 1) {
                manager.enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND_OR_REPLACE, any<OneTimeWorkRequest>())
            }
            verify(exactly = 0) {
                manager.enqueueUniqueWork(workId, ExistingWorkPolicy.APPEND, any<OneTimeWorkRequest>())
            }
        } finally {
            acknowledgment.cancel(false)
            unmockkObject(WorkManager.Companion)
            Files.delete(directory)
        }
    }
}
