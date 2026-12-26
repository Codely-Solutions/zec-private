package co.electriccoin.zcash.crash.android.internal.local

import android.content.Context
import androidx.annotation.AnyThread
import co.electriccoin.zcash.crash.ReportableException
import co.electriccoin.zcash.crash.android.internal.CrashReporter
import co.electriccoin.zcash.spackle.LazyWithArgument
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Keep local exception summaries separate from opt-in remote reporting.
 */
internal class LocalCrashReporter(
    private val applicationContext: Context
) : CrashReporter {
    private val crashReportingScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    @AnyThread
    override fun reportCaughtException(exception: Throwable) {
        crashReportingScope.launch {
            AndroidExceptionReporter.reportException(
                applicationContext,
                ReportableException.new(applicationContext, exception, false)
            )
        }
    }

    override fun enable() {
        // This setting applies to remote reporting.
    }

    override fun disableAndDelete() {
        // This setting applies to remote reporting.
    }

    companion object {
        private val lazyWithArgument =
            LazyWithArgument<Context, CrashReporter> {
                AndroidUncaughtExceptionHandler.register(it)
                LocalCrashReporter(it.applicationContext)
            }

        fun getInstance(context: Context): CrashReporter = lazyWithArgument.getInstance(context)
    }
}
