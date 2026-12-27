package co.electriccoin.zcash.crash.android

import android.content.Context
import co.electriccoin.zcash.crash.ExceptionPath
import co.electriccoin.zcash.crash.ReportableException
import co.electriccoin.zcash.spackle.Twig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

suspend fun ExceptionPath.getExceptionDirectory(context: Context): File? = withContext(Dispatchers.IO) {
    val directory = File(File(context.noBackupFilesDir, LOG_DIRECTORY_NAME), EXCEPTION_DIRECTORY_NAME)
    try {
        validateDir(directory)
        directory
    } catch (_: IllegalArgumentException) {
        Twig.info { "Unable to get exception directory" }
        null
    }
}

suspend fun ExceptionPath.getExceptionPath(
    context: Context,
    exception: ReportableException
): File? {
    val exceptionDirectory =
        getExceptionDirectory(context)
            ?: return null

    return File(exceptionDirectory, newExceptionFileName(exception))
}
