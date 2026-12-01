package co.electriccoin.zcash.ui.screen.connectledger.handshake

import android.graphics.Bitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import co.electriccoin.zcash.ledger.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LedgerHandshakeCompletionViewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun recordedApprovalOffersContinueWithoutAnotherLedgerPrompt() {
        var continued = false
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                LedgerHandshakeView(
                    LedgerHandshakeState.previewConnecting.copy(
                        title = stringRes(R.string.ledger_handshake_completed_title),
                        message = stringRes(R.string.ledger_handshake_completed_message),
                        isConnecting = false,
                        showApprovalCallout = false,
                        primaryButton = ButtonState(stringRes(R.string.ledger_connect_continue)) { continued = true },
                    )
                )
            }
        }

        compose.onNodeWithText("Ledger approval complete").assertIsDisplayed()
        compose.onNodeWithText("Your Ledger approved sharing this Zcash account.").assertIsDisplayed()
        compose.onNodeWithText("Approve on Your Ledger").assertDoesNotExist()
        compose.onNodeWithText("Your Recovery Phrase Stays Safe").assertDoesNotExist()
        capture()
        compose.onNodeWithText("Continue").performClick()
        assertTrue(continued)
    }

    private fun capture() {
        val directory = System.getProperty("private.review.captureDir")?.let(::File) ?: return
        check(directory.isDirectory || directory.mkdirs())
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(directory, "ledger-approval-complete.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
