package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.util.concurrent.TimeUnit

/** Removes temporary share files after the receiving app has had time to read them. */
class DeleteDiagnosticExportWorker(
    context: Context,
    parameters: WorkerParameters
) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val name = inputData.getString(FILE_NAME)?.takeIf {
            it != "." && it != ".." && File(it).name == it
        } ?: return Result.failure()
        val directory = if (inputData.getBoolean(QR_IMAGE, false)) QR_DIRECTORY else DIRECTORY
        val file = File(File(applicationContext.cacheDir, directory), name)
        return if (!file.exists() || file.delete()) Result.success() else Result.retry()
    }

    companion object {
        const val DIRECTORY = "diagnostic_exports"
        internal const val QR_DIRECTORY = "zodl_qr_images"
        private const val FILE_NAME = "file-name"
        private const val QR_IMAGE = "qr-image"
        private const val RETENTION_HOURS = 1L

        /** Android may defer this cleanup while the app is force-stopped or background work is restricted. */
        fun schedule(context: Context, file: File) = schedule(context, file, qr = false)

        internal fun scheduleQr(context: Context, file: File) = schedule(context, file, qr = true)

        private fun schedule(context: Context, file: File, qr: Boolean) = WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<DeleteDiagnosticExportWorker>()
                .setInputData(workDataOf(FILE_NAME to file.name, QR_IMAGE to qr))
                .setInitialDelay(RETENTION_HOURS, TimeUnit.HOURS)
                .build()
        )
    }
}
