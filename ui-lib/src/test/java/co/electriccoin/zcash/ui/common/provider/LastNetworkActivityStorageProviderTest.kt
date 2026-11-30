package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.preference.AndroidPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LastNetworkActivityStorageProviderTest {
    private val key = PreferenceKey("last_network_activity_epoch")
    private val initial = Instant.ofEpochMilli(1000L)
    private val later = Instant.ofEpochMilli(2000L)

    @Test
    fun retirementWhileObservationWaitsOnTimestampStorageKeepsTheOriginalTime() = runTest {
        val (stamp, preferences) = timestampStorage()
        val engine = mockk<Synchronizer>()
        val transport = WalletTransportAccess()
        val wallet = WalletWriteAccess()
        val first = async(start = CoroutineStart.UNDISPATCHED) { stamp.stamp(initial) { true } }
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            stamp.stampWalletSync(wallet, wallet.token(), later) { !transport.isRetired(engine) }
        }
        transport.retire(engine)

        assertTrue(first.await())
        assertFalse(waiting.await())
        assertEquals(initial, stamp.latestObserved)
        assertEquals(initial.toEpochMilli(), preferences.getLong(key))
    }

    @Test
    fun retirementAfterStorageAdmissionButBeforeAndroidCommitPreventsTheWrite() = runTest {
        val (stamp, preferences) = timestampStorage()
        assertTrue(stamp.stamp(initial) { true })
        val engine = mockk<Synchronizer>()
        val transport = WalletTransportAccess()
        val wallet = WalletWriteAccess()
        val waiting = async(start = CoroutineStart.UNDISPATCHED) {
            stamp.stampWalletSync(wallet, wallet.token(), later) { !transport.isRetired(engine) }
        }
        assertFalse(waiting.isCompleted)
        transport.retire(engine)

        assertFalse(waiting.await())
        assertEquals(initial, stamp.latestObserved)
        assertEquals(initial.toEpochMilli(), preferences.getLong(key))
    }

    private fun TestScope.timestampStorage(): Pair<LastNetworkActivityStorageProvider, AndroidPreferenceProvider> {
        val shared = RuntimeEnvironment.getApplication().getSharedPreferences("sync-observation", Context.MODE_PRIVATE)
        val preferences = AndroidPreferenceProvider(shared, StandardTestDispatcher(testScheduler, "preference I/O"))
        val holder = mockk<StandardPreferenceProvider> {
            coEvery { this@mockk.invoke() } returns preferences
        }
        return LastNetworkActivityStorageProviderImpl(holder) to preferences
    }
}
