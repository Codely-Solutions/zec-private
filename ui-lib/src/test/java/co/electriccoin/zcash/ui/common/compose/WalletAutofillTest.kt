package co.electriccoin.zcash.ui.common.compose

import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewStructure
import android.view.ViewGroup
import co.electriccoin.zcash.ui.common.extension.setContentCompat
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import androidx.compose.ui.autofill.ContentDataType
import co.electriccoin.zcash.ui.design.component.walletAutofillExclusion
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.activity.ComponentActivity
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.component.ZodlViewingKeyTextField
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

internal fun SemanticsConfiguration.assertNoAutofill() {
    assertEquals(ContentDataType.None, this[SemanticsProperties.ContentDataType])
    assertEquals(walletAutofillExclusion, this[SemanticsProperties.ContentType])
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletAutofillTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun walletWindowsExcludeDescendantsAfterSplash() {
        val app = RuntimeEnvironment.getApplication()
        val starting = ContextThemeWrapper(app, R.style.Theme_App_Starting)
        val theme = TypedValue()
        val postSplash = androidx.core.splashscreen.R.attr.postSplashScreenTheme
        assertTrue(starting.theme.resolveAttribute(postSplash, theme, true))
        for (resource in listOf(theme.resourceId, R.style.Theme_App_Transparent)) {
            val value = TypedValue()
            val window = ContextThemeWrapper(app, resource)
            assertTrue(window.theme.resolveAttribute(android.R.attr.importantForAutofill, value, true))
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, value.data)
        }
        compose.runOnUiThread { compose.activity.setTheme(theme.resourceId) }
        val windows = mutableMapOf<String, View>()
        compose.setContent {
            ObserveWindow("wallet", windows)
            Dialog(onDismissRequest = {}) { ObserveWindow("dialog", windows) }
            Popup { ObserveWindow("popup", windows) }
            ModalBottomSheet(onDismissRequest = {}) { ObserveWindow("sheet", windows) }
        }
        compose.runOnIdle {
            assertEquals(setOf("wallet", "dialog", "popup", "sheet"), windows.keys)
            windows.forEach { (name, view) -> assertTrue(!view.isImportantForAutofill, name) }
        }
    }

    @Composable
    private fun ObserveWindow(name: String, windows: MutableMap<String, View>) {
        val current = LocalView.current
        SideEffect { windows[name] = current }
    }

    @Test
    fun manualAutofillDoesNotIncludeWalletText() {
        val windows = mutableMapOf<String, View>()
        compose.runOnUiThread {
            compose.activity.setContentCompat {
                ObserveWindow("wallet", windows)
                ZcashTheme { ZodlViewingKeyTextField(TextFieldState(stringRes("synthetic"), onValueChange = {})) }
            }
        }
        compose.onNode(hasSetTextAction()).assertExists()
        compose.runOnIdle {
            val host = windows.getValue("wallet")
            val flags = View.AUTOFILL_FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            val control = mockk<ViewStructure>(relaxed = true)
            every { control.autofillId } returns host.autofillId
            every { control.newChild(any()) } returns control
            host.dispatchProvideAutofillStructure(control, flags)
            verify(atLeast = 1) { control.setAutofillValue(match { it.isText && it.textValue == "synthetic" }) }

            val root = compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0)
            val request = mockk<ViewStructure>(relaxed = true)
            root.dispatchProvideAutofillStructure(request, flags)
            verify { request.setChildCount(0) }
            verify(exactly = 0) { request.newChild(any()) }
            verify(exactly = 0) { request.setAutofillValue(any()) }
            verify(exactly = 0) { request.setText(any()) }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun manualAutofillCannotReadAnEditableSheet() {
        val windows = mutableMapOf<String, View>()
        compose.setContent {
            ZcashTheme {
                ModalBottomSheet(onDismissRequest = {}) {
                    ObserveWindow("sheet", windows)
                    PrivateSheetField {
                        ObserveWindow("editor", windows)
                        ZodlViewingKeyTextField(TextFieldState(stringRes("synthetic"), onValueChange = {}))
                    }
                }
            }
        }
        compose.onNode(hasSetTextAction()).assertExists()
        compose.runOnIdle {
            val flags = View.AUTOFILL_FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            fun capture(view: View): ViewStructure {
                val structure = mockk<ViewStructure>(relaxed = true)
                every { structure.autofillId } returns view.autofillId
                every { structure.newChild(any()) } returns structure
                view.dispatchProvideAutofillStructure(structure, flags)
                return structure
            }
            val control = capture(windows.getValue("editor"))
            verify { control.setAutofillValue(match { it.isText && it.textValue == "synthetic" }) }
            val request = capture(windows.getValue("sheet"))
            verify(exactly = 0) { request.setAutofillValue(match { it.isText && it.textValue == "synthetic" }) }
            verify(exactly = 0) { request.setText("synthetic") }
        }
    }

    @Test
    fun viewingKeyDoesNotAdvertisePasswordAutofill() {
        compose.setContent {
            ZcashTheme { ZodlViewingKeyTextField(TextFieldState(stringRes("synthetic"), onValueChange = {})) }
        }
        compose.onNode(hasSetTextAction()).fetchSemanticsNode().config.assertNoAutofill()
    }
}
