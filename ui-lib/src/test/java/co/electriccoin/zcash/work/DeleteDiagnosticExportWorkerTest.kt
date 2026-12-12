package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.Data
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeleteDiagnosticExportWorkerTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun release49QrCleanupStillTargetsTheQrDirectoryAfterUpgrade() = runTest {
        val name = "zodl_viewing_key_qr_handoff-123.png"
        val qr = cached(DeleteDiagnosticExportWorker.QR_DIRECTORY, name)
        val diagnostic = cached(DeleteDiagnosticExportWorker.DIRECTORY, name)

        val result = runWork(workDataOf("file-name" to name, "qr-image" to true))

        assertEquals(ListenableWorker.Result.success(), result)
        assertFalse(qr.exists())
        assertTrue(diagnostic.exists())
    }

    @Test
    fun currentQrAndOldDiagnosticJobsKeepTheirOwnDirectories() = runTest {
        val name = "zcash_address_qr_handoff-321.png"
        val qr = cached(DeleteDiagnosticExportWorker.QR_DIRECTORY, name)
        val diagnostic = cached(DeleteDiagnosticExportWorker.DIRECTORY, name)

        assertEquals(ListenableWorker.Result.success(), runWork(workDataOf("qr-file-name" to name)))
        assertFalse(qr.exists())
        assertTrue(diagnostic.exists())
        assertEquals(ListenableWorker.Result.success(), runWork(workDataOf("file-name" to name, "qr-image" to false)))
        assertFalse(diagnostic.exists())
    }

    private suspend fun runWork(data: Data): ListenableWorker.Result {
        val context = mockk<Context> { every { cacheDir } returns directory.root }
        val parameters = mockk<WorkerParameters>(relaxed = true) { every { inputData } returns data }
        return DeleteDiagnosticExportWorker(context, parameters).doWork()
    }

    private fun cached(cache: String, name: String): File =
        File(File(directory.root, cache).apply { mkdirs() }, name).apply { writeText("synthetic share") }
}
