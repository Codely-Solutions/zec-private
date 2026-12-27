package co.electriccoin.zcash.ui.common.usecase

import android.content.Intent
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@OptIn(ExperimentalCoroutinesApi::class)
class ShareViewingKeyTextTest {
    @Test
    fun onlyApprovedTextLeavesTheWalletWithoutFileGrants() = runTest {
        val context = RuntimeEnvironment.getApplication()
        val access = WalletWriteAccess()
        val share = ShareViewingKeyText(context, access)
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            share("synthetic") { true }
            val chooser = shadowOf(context).nextStartedActivity
            assertEquals(Intent.ACTION_CHOOSER, chooser.action)
            val send = checkNotNull(chooser.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java))
            assertEquals(Intent.ACTION_SEND, send.action)
            assertEquals("text/plain", send.type)
            assertEquals("synthetic", send.getStringExtra(Intent.EXTRA_TEXT))
            assertFalse(send.hasExtra(Intent.EXTRA_STREAM))
            assertEquals(0, send.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
            share("retired") { false }
            access.beginReset()
            share("reset") { true }
            assertNull(shadowOf(context).nextStartedActivity)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
