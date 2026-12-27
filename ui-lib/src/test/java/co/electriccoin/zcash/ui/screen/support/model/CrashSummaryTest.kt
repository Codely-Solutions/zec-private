package co.electriccoin.zcash.ui.screen.support.model

import co.electriccoin.zcash.crash.ExceptionPath
import co.electriccoin.zcash.crash.android.getExceptionPath
import co.electriccoin.zcash.crash.fixture.ReportableExceptionFixture
import co.electriccoin.zcash.crash.write
import kotlinx.coroutines.runBlocking
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CrashSummaryTest {
    @Test
    fun onlyPrivateSummariesReachSupport() = runBlocking {
        val context = RuntimeEnvironment.getApplication()
        repeat(6) { index ->
            val report = ReportableExceptionFixture.new(
                className = "Fixture$index",
                time = Instant.fromEpochSeconds(1000L + index)
            )
            val path = checkNotNull(ExceptionPath.getExceptionPath(context, report))
            assertTrue(path.startsWith(context.noBackupFilesDir))
            report.write(path)
            assertEquals(
                listOf("App version: 1.0.2", "Is uncaught: true", "Time: ${report.time}", report.exceptionClass),
                path.readLines()
            )
        }
        val listed = CrashInfo.all(context)
        assertEquals((5 downTo 1).map { "Fixture$it" }, listed.map { it.exceptionClassName })
        assertTrue(listed.all { it.isUncaught })
    }
}
