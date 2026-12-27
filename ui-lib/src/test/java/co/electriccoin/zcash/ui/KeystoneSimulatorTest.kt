package co.electriccoin.zcash.ui

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.screen.scankeystone.e2e.E2eKeystoneQrFrameSource
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeystoneSimulatorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun resumedScanUsesTheLatestCallbackAndDeliversEachLineOnce() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val context: Context = RuntimeEnvironment.getApplication()
        val file = E2eKeystoneQrFrameSource.inboxFile(context)
        val received = mutableListOf<String>()
        val label = mutableStateOf("before")
        check(!file.exists())
        try {
            file.writeText("one\n")
            owner.lifecycle.currentState = Lifecycle.State.STARTED
            compose.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    assertEquals(file, E2eKeystoneQrFrameSource.inboxFile(LocalContext.current))
                    assertEquals(owner, LocalLifecycleOwner.current)
                    androidx.compose.material3.Text(label.value)
                    val current = label.value
                    E2eKeystoneQrFrameSource.Compose { received.add("$current-$it") }
                }
            }
            compose.mainClock.advanceTimeBy(500)
            compose.runOnIdle {
                assertEquals(emptyList(), received)
                label.value = "first"
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(600)
            compose.onNodeWithText("first").assertExists()
            compose.runOnIdle {
                assertEquals(listOf("first-one"), received)
                owner.lifecycle.currentState = Lifecycle.State.STARTED
                file.appendText("two\n")
            }
            compose.mainClock.advanceTimeBy(500)
            compose.runOnIdle {
                assertEquals(listOf("first-one"), received)
                label.value = "second"
                owner.lifecycle.currentState = Lifecycle.State.RESUMED
            }
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(600)
            assertEquals(listOf("first-one", "second-two"), received)
        } finally {
            owner.lifecycle.currentState = Lifecycle.State.DESTROYED
            file.delete()
        }
    }
}
