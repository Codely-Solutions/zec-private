package co.electriccoin.zcash.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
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
        val tax = inputData.getString(TAX_STAGING)
        return if (tax == null) {
            val directory = if (inputData.getBoolean(QR_IMAGE, false)) QR_DIRECTORY else DIRECTORY
            val file = File(File(applicationContext.cacheDir, directory), name)
            if (!file.exists() || file.delete()) Result.success() else Result.retry()
        } else {
            removeTaxFile(tax, name)
        }
    }

    private fun removeTaxFile(tax: String, name: String): Result {
        if (!TAX_PATTERN.matches(tax) || !name.endsWith(".csv")) return Result.failure()
        val parent = File(applicationContext.cacheDir, TAX_DIRECTORY)
        val folder = File(parent, tax)
        val csv = File(folder, name)
        return when {
            !folder.exists() -> Result.success()
            !Files.isDirectory(parent.toPath(), NOFOLLOW_LINKS) -> Result.failure()
            !Files.isDirectory(folder.toPath(), NOFOLLOW_LINKS) -> Result.failure()
            csv.exists() && !csv.delete() -> Result.retry()
            else -> {
                folder.delete()
                Result.success()
            }
        }
    }

    companion object {
        const val DIRECTORY = "diagnostic_exports"
        internal const val QR_DIRECTORY = "zodl_qr_images"
        internal const val TAX_DIRECTORY = "tax_exports"
        private const val TAX_STAGING = "tax-staging"
        internal val TAX_PATTERN = Regex("tax-[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}")
        private const val FILE_NAME = "file-name"
        private const val QR_IMAGE = "qr-image"
        private const val ENQUEUE_TIMEOUT_SECONDS = 10L
        private const val RETENTION_HOURS = 1L

        /** Android may defer this cleanup while the app is force-stopped or background work is restricted. */
        fun schedule(context: Context, file: File) = schedule(context, file, qr = false)

        internal fun scheduleTax(context: Context, file: File) {
            val staging = checkNotNull(file.parentFile).name
            require(TAX_PATTERN.matches(staging))
            val work = OneTimeWorkRequestBuilder<DeleteDiagnosticExportWorker>()
                .setInputData(workDataOf(FILE_NAME to file.name, TAX_STAGING to staging))
                .setInitialDelay(RETENTION_HOURS, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueue(work).result.get(ENQUEUE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }

        internal fun scheduleQr(context: Context, file: File) = schedule(context, file, qr = true)

        private fun schedule(context: Context, file: File, qr: Boolean) = WorkManager.getInstance(context).enqueue(
            OneTimeWorkRequestBuilder<DeleteDiagnosticExportWorker>()
                .setInputData(workDataOf(FILE_NAME to file.name, QR_IMAGE to qr))
                .setInitialDelay(RETENTION_HOURS, TimeUnit.HOURS)
                .build()
        )
    }
}
