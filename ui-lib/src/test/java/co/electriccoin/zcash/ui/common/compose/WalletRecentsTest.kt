package co.electriccoin.zcash.ui.common.compose

import android.app.Activity
import io.mockk.mockk
import io.mockk.verify
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletRecentsTest {
    @Test
    fun disablesTaskSnapshotsWithoutChangingForegroundWindowFlags() {
        val activity = mockk<Activity>(relaxed = true)
        activity.hideWalletInRecents()
        verify(exactly = 1) { activity.setRecentsScreenshotEnabled(false) }
        verify(exactly = 0) { activity.window }
    }
}
