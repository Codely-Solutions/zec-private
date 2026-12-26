package co.electriccoin.zcash.crash.android.internal.local

import android.content.Context
import co.electriccoin.zcash.crash.ExceptionPath
import co.electriccoin.zcash.crash.ReportableException
import co.electriccoin.zcash.crash.android.getExceptionPath
import co.electriccoin.zcash.crash.write

internal object AndroidExceptionReporter {
    internal suspend fun reportException(
        context: Context,
        reportableException: ReportableException
    ) {
        val exceptionPath =
            ExceptionPath.getExceptionPath(context, reportableException)
                ?: return

        reportableException.write(exceptionPath)
    }
}
