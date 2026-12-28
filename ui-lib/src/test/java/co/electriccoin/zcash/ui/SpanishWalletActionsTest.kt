package co.electriccoin.zcash.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.screen.about.view.AboutMainContent
import co.electriccoin.zcash.ui.screen.updates.AppUpdateContent
import co.electriccoin.zcash.ui.screen.updates.AppUpdateNotice
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
class SpanishWalletActionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun narrowNoticeKeepsBothUpdateActionsAvailable() {
        val events = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                AppUpdateNotice("1.2.3", { events += "view" }, { events += "dismiss" })
            }
        }
        compose.onNodeWithText("ZEC Private 1.2.3 ya está disponible").assertIsDisplayed()
        compose.onNodeWithText("Ver actualización").assertIsDisplayed().performClick()
        compose.onNodeWithText("Cerrar").assertIsDisplayed().performClick()
        assertEquals(listOf("view", "dismiss"), events)
    }

    @Test
    fun aboutShowsTheInstalledVersionAndReleaseBeforeLegalLinks() {
        val events = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                AboutMainContent(
                    onPrivacyPolicy = {}, onTermsOfUse = {}, versionInfo = VersionInfoFixture.new(),
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                ) {
                    AppUpdateContent(
                        checking = false, current = false, failed = false, availableTag = "1.2.3",
                        onCheck = { events += "check" }, onOpenRelease = { events += "release" }, onObtainium = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Versión 1.0.0").assertIsDisplayed()
        compose.onNodeWithContentDescription("Versión 1.0.0", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("ZEC Private 1.2.3 ya está disponible").assertIsDisplayed()
        compose.onNodeWithText("Ver versión en GitHub").assertIsDisplayed().performClick()
        compose.onNodeWithText("Buscar actualizaciones").performClick()
        assertEquals(listOf("release", "check"), events)
    }

    @Test
    fun networkAndIrreversibleActionWarningsUseSpanish() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals("Ingresa una dirección válida de ZEC.", app.getString(R.string.private_recipient_invalid, "ZEC"))
        val payment = app.getString(R.string.private_explorer_destination, "Zcash")
        assertEquals("Ver pago en Zcash 2", app.getString(R.string.private_view_in_explorer_numbered, payment, 2))
        assertTrue(app.getString(R.string.addressBook_alert_message).contains("no se puede deshacer"))
        assertTrue(app.getString(R.string.private_support_failed).contains("No se envió nada"))
    }
}
