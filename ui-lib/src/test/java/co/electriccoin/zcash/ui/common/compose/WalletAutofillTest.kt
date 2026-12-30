package co.electriccoin.zcash.ui.common.compose

import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.View
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.semantics.SemanticsConfiguration
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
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
    assertEquals(ContentType("notApplicable"), this[SemanticsProperties.ContentType])
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletAutofillTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun walletWindowsExcludeDescendantsAfterSplash() {
        val app = RuntimeEnvironment.getApplication()
        val starting = ContextThemeWrapper(app, R.style.Theme_App_Starting)
        val theme = TypedValue()
        val postSplash = androidx.core.splashscreen.R.attr.postSplashScreenTheme
        assertTrue(starting.theme.resolveAttribute(postSplash, theme, true))
        for (resource in listOf(theme.resourceId, R.style.Theme_App_Transparent)) {
            val view = View(ContextThemeWrapper(app, resource))
            assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, view.importantForAutofill)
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
