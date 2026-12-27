package co.electriccoin.zcash.work

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.common.provider.LastNetworkActivityStorageProviderImpl
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MigrationActivityStorageTest {
    @Test
    fun foregroundObservationProtectsReadersBeforePersistence() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun reopen() = LastNetworkActivityStorageProviderImpl(StandardPreferenceProvider(context))
        val storage = reopen()
        val previous = storage.get()
        val before = Instant.now()
        storage.rememberSync()
        assertTrue(requireNotNull(storage.get()) >= before)
        assertEquals(previous, reopen().get())
    }

    @Test
    fun syncCannotShortenAnUncertainCrossingAndSuccessReplacesTheReservation() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        fun reopen() = LastNetworkActivityStorageProviderImpl(StandardPreferenceProvider(context))
        val reservation = Instant.ofEpochSecond(Instant.now().epochSecond + 180)
        val storage = reopen()
        storage.recordCrossing(reservation)
        val before = Instant.ofEpochMilli(Instant.now().toEpochMilli())
        storage.stampNow()
        assertEquals(reservation, reopen().get())
        val success = reservation.minusSeconds(60)
        storage.recordCrossing(success)
        assertEquals(success, reopen().get())
        storage.recordCrossing(Instant.EPOCH)
        val sync = requireNotNull(reopen().get())
        assertTrue(sync >= before && sync < success)
    }
}
