package co.electriccoin.zcash.ui.screen.connectledger.handshake

import android.content.res.Configuration
import android.graphics.Bitmap
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
        capture("ledger-approval-complete.png")
        compose.onNodeWithText("Continue").performClick()
        assertTrue(continued)
    }

    @Test
    fun expiredApprovalOffersOnlyBackWithLargeText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(context.resources.configuration).apply { fontScale = 2f }
        var returned = false
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(
                    LocalDensity.current.density,
                    config.fontScale,
                ),
            ) {
                ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                    LedgerHandshakeView(
                        LedgerHandshakeState.previewConnecting.copy(
                            title = stringRes(R.string.ledger_handshake_unavailable_title),
                            message = stringRes(R.string.ledger_handshake_unavailable_message),
                            isConnecting = false,
                            showApprovalCallout = false,
                            primaryButton = ButtonState(stringRes(R.string.ledger_handshake_recovery_back)) {
                                returned = true
                            },
                        )
                    )
                }
            }
        }

        compose.onNodeWithText("Ledger setup unavailable").assertIsDisplayed()
        compose.onNodeWithText("Go back and start Ledger setup again.").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertDoesNotExist()
        compose.onNodeWithText("Your Recovery Phrase Stays Safe").assertDoesNotExist()
        capture("ledger-approval-unavailable-large-text.png")
        compose.onNodeWithText("Back").performClick()
        assertTrue(returned)
    }

    private fun capture(name: String) {
        val directory = System.getProperty("private.review.captureDir")?.let(::File) ?: return
        check(directory.isDirectory || directory.mkdirs())
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(directory, name).outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
