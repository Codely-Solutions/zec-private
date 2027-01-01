package co.electriccoin.zcash.ui.screen.tor.settings

import android.content.ActivityNotFoundException
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.ViewModelStore
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.OptInExchangeRateAndTorUseCase
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import co.electriccoin.zcash.ui.screen.tor.optin.TorOptInState
import co.electriccoin.zcash.ui.screen.tor.optin.TorOptInView
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.util.SettingsUtil
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class TorChoiceSemanticsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun bothTorScreensDiscloseTheSeparatePriceSetting() {
        val settings = mutableStateOf(false)
        val disclosure = RuntimeEnvironment.getApplication().getString(R.string.tor_conversion_exception)
        compose.setContent {
            ZcashTheme {
                if (settings.value) {
                    TorSettingsView(TorSettingsState(true, {}, {}))
                } else {
                    TorOptInView(TorOptInState({}, {}, {}))
                }
            }
        }
        compose.onNodeWithText(disclosure).assertExists()
        settings.value = true
        compose.onNodeWithText(disclosure).assertExists()
    }

    @Test
    fun unsetTorAllowsAnExplicitOptOutWithoutEnablingTorFirst() {
        val context = RuntimeEnvironment.getApplication()
        val preference = MutableStateFlow<Boolean?>(null)
        val writes = mutableListOf<Boolean>()
        val store = ViewModelStore()
        val saveChoice = mockk<OptInExchangeRateAndTorUseCase>()
        coEvery { saveChoice(any()) } answers {
            writes.add(firstArg())
            preference.value = writes.last()
        }
        val vm = TorSettingsVM(
            IsTorEnabledUseCase(mockk { every { observe() } returns preference }),
            mockk(relaxed = true),
            saveChoice
        )
        store.put("tor", vm)
        try {
            compose.setContent {
                ZcashTheme { vm.state.collectAsState().value?.let { TorSettingsView(it) } }
            }
            compose.waitUntil(5_000) { vm.state.value != null }
            val save = compose.onNodeWithText(context.getString(R.string.currencyConversion_saveBtn))
            save.assertIsNotEnabled()
            compose.onNodeWithText(context.getString(R.string.currencyConversion_learnMoreOptionDisable)).performClick()
            save.assertIsEnabled().performClick()
            compose.waitUntil(5_000) { writes.isNotEmpty() }
            save.assertIsNotEnabled()
            compose.runOnIdle { assertEquals(listOf(false), writes) }
        } finally {
            store.clear()
        }
    }

    @Test
    fun savedChoiceResetsSaveAndCloseDismissesWithoutAnotherWrite() {
        val context = RuntimeEnvironment.getApplication()
        val stored = mutableStateOf(false)
        var closed = 0
        compose.setContent {
            ZcashTheme {
                TorSettingsView(TorSettingsState(stored.value, { stored.value = it }, { closed++ }))
            }
        }
        compose.onNodeWithText(context.getString(R.string.tor_settings_subtitle)).assertExists()
        val save = compose.onNodeWithText(context.getString(R.string.currencyConversion_saveBtn))
        save.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.torSetup_ccSheet_enable)).performClick()
        save.assertIsEnabled().performClick()
        save.assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.currencyConversion_learnMoreOptionDisable)).performClick()
        save.assertIsEnabled()
        compose.onNodeWithContentDescription(context.getString(R.string.general_close)).performClick()
        compose.runOnIdle {
            assertEquals(1, closed)
            assertEquals(true, stored.value)
        }
    }

    @Test
    fun blockedShortcutShowsManualRestartAndAllowsAnotherAttempt() {
        val context = RuntimeEnvironment.getApplication()
        var attempts = 0
        val launcher = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) {
                assertEquals("package:" + context.packageName, intent.dataString)
                when (++attempts) {
                    1 -> throw ActivityNotFoundException()
                    2 -> throw SecurityException()
                }
            }
        }
        compose.setContent { ZcashTheme { TorRestartRequiredView { SettingsUtil.openAppSettings(launcher) } } }
        val open = compose.onNodeWithText(context.getString(R.string.tor_protection_open_android_settings))
        val manual = compose.onNodeWithText(context.getString(R.string.tor_protection_manual_restart))
        repeat(2) {
            open.performClick()
            manual.assertExists()
        }
        open.performClick()
        manual.assertDoesNotExist()
        compose.runOnIdle { assertEquals(3, attempts) }
    }

    @Test
    fun pendingSelectionSurvivesRecreationAndBlocksCompetingTaps() {
        val context = RuntimeEnvironment.getApplication()
        val busy = mutableStateOf<Boolean?>(true)
        compose.setContent {
            ZcashTheme { TorSettingsView(TorSettingsState(false, {}, {}, saving = busy.value)) }
        }
        val enable = compose.onNodeWithText(context.getString(R.string.torSetup_ccSheet_enable))
        val disable = compose.onNodeWithText(context.getString(R.string.currencyConversion_learnMoreOptionDisable))
        enable.assertIsSelected().assertIsNotEnabled()
        disable.assertIsNotSelected().assertIsNotEnabled()
        compose.onNodeWithText(context.getString(R.string.choose_server_saving)).assertIsNotEnabled()
        busy.value = null
        disable.assertIsEnabled().assertIsSelected()
        enable.assertIsEnabled().assertIsNotSelected()
    }

    @Test
    fun selectionFollowsBothChoicesBeforeSaving() {
        val context = RuntimeEnvironment.getApplication()
        val saved = mutableListOf<Boolean>()
        val state = TorSettingsState(false, { saved += it }, {})
        compose.setContent { ZcashTheme { TorSettingsView(state) } }

        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        val enable = compose.onNodeWithText(context.getString(R.string.torSetup_ccSheet_enable))
        val disable = compose.onNodeWithText(context.getString(R.string.currencyConversion_learnMoreOptionDisable))
        disable.assert(radio).assertIsSelected()
        enable.assert(radio).assertIsNotSelected().performClick()
        enable.assertIsSelected()
        disable.assertIsNotSelected().performClick()
        disable.assertIsSelected()
        enable.assertIsNotSelected()
        assertEquals(emptyList(), saved)
        enable.performClick()
        compose.onNodeWithText(context.getString(R.string.currencyConversion_saveBtn)).performClick()
        compose.runOnIdle { assertEquals(listOf(true), saved) }
    }
}
