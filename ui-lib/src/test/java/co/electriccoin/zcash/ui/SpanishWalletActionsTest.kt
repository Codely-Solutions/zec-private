package co.electriccoin.zcash.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppBarWithAccountSelection
import co.electriccoin.zcash.ui.common.appbar.balanceVisibilityButton
import co.electriccoin.zcash.ui.design.component.listitem.ZashiListItem
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.fixture.VersionInfoFixture
import co.electriccoin.zcash.ui.screen.about.view.AboutMainContent
import co.electriccoin.zcash.ui.screen.hotfix.enhancement.transactionRefreshState
import co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixView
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
    fun balanceControlNamesWhatTheNextTapWillDo() {
        val hidden = mutableStateOf<Boolean?>(null)
        compose.setContent {
            ZcashTheme {
                ZashiTopAppBarWithAccountSelection(
                    ZashiMainTopAppBarState.preview.copy(
                        balanceVisibilityButton = balanceVisibilityButton(hidden.value) { hidden.value = it }
                    )
                )
            }
        }
        compose.onNodeWithContentDescription("Cargando visibilidad de saldos").assertIsNotEnabled()
        compose.runOnIdle { hidden.value = true }
        compose.onNodeWithContentDescription("Mostrar saldos").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Ocultar saldos").assertIsDisplayed().performClick()
        compose.onNodeWithContentDescription("Mostrar saldos").assertIsDisplayed()
    }

    @Test
    fun decoratedRowExposesItsTextAndOneActionWithoutRepeatingTheTitle() {
        var clicks = 0
        compose.setContent {
            ZcashTheme {
                ZashiListItem(
                    title = "Cuenta",
                    subtitle = "Solo lectura",
                    icon = imageRes(R.drawable.ic_home_more),
                    badge = imageRes(R.drawable.ic_home_more),
                    onClick = { clicks++ }
                )
            }
        }
        compose.onNodeWithContentDescription("Cuenta", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Solo lectura").assertIsDisplayed().performClick()
        assertEquals(1, clicks)
    }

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
    fun cachedUpdateCheckShowsWhenItFinishedAndAllowsAnotherCheck() {
        var checks = 0
        compose.setContent {
            ZcashTheme {
                AppUpdateContent(
                    checking = false, currentAsOf = 100L, failed = false, availableTag = null,
                    onCheck = { checks++ }, onOpenRelease = {}, onObtainium = {},
                )
            }
        }
        compose.onNodeWithText("Última comprobación", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Buscar actualizaciones").performClick()
        assertEquals(1, checks)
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
                        checking = false, currentAsOf = null, failed = false, availableTag = "1.2.3",
                        onCheck = { events += "check" }, onOpenRelease = { events += "release" }, onObtainium = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Versión 1.0.0").assertIsDisplayed()
        compose.onNodeWithContentDescription("Versión 1.0.0", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("ZEC Private 1.2.3 ya está disponible").assertIsDisplayed()
        compose.onNodeWithText("descarga zec-private-latest.apk", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Ver versión en GitHub").assertIsDisplayed().performClick()
        compose.onNodeWithText("Buscar actualizaciones").performClick()
        assertEquals(listOf("release", "check"), events)
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test
    fun transactionRefreshAnnouncesInvalidInput() {
        compose.setContent {
            ZcashTheme {
                EphemeralHotfixView(transactionRefreshState("abc", false, null, {}, {}, {}))
            }
        }
        compose.onNodeWithText("64 caracteres", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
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
