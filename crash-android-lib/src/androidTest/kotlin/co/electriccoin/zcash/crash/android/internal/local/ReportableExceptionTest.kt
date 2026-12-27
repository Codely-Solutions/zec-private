package co.electriccoin.zcash.crash.android.internal.local

import co.electriccoin.zcash.crash.ReportableException
import co.electriccoin.zcash.crash.fixture.ReportableExceptionFixture
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ReportableExceptionTest {
    @Test
    fun privateDetailsNeverEnterTheCrashBroadcast() {
        val failure = IllegalArgumentException("synthetic detail", IllegalStateException("synthetic cause"))
        val summary = ReportableException.new(ApplicationProvider.getApplicationContext(), failure, false)
        val extras = summary.toBundle()
        assertEquals(4, extras.size())
        assertFalse(extras.toString().contains("synthetic"))
        assertEquals(failure.javaClass.name, ReportableException.fromBundle(extras).exceptionClass)
    }

    @Test
    fun bundle() {
        val reportableException = ReportableExceptionFixture.new()

        val bundle = reportableException.toBundle()
        val fromBundle = ReportableException.fromBundle(bundle)

        assertEquals(reportableException, fromBundle)
    }
}
