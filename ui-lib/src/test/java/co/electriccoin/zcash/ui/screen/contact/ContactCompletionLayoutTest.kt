package co.electriccoin.zcash.ui.screen.contact

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.PickerState
import co.electriccoin.zcash.ui.design.component.TextFieldState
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
import kotlin.test.assertEquals
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-rUS-w393dp-h760dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ContactCompletionLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aSavedContactHasReadOnlyFieldsAndAVisibleBackAction() {
        var exits = 0
        val back = { exits += 1 }
        val state = ABContactState(
            info = null,
            title = stringRes(R.string.contact_saved),
            walletAddress = TextFieldState(
                value = stringRes("test-contact-destination"),
                isEnabled = false,
                onValueChange = {},
            ),
            contactName = TextFieldState(stringRes("Example contact"), isEnabled = false, onValueChange = {}),
            chain = PickerState(null, null, stringRes("Bitcoin"), stringRes("Select"), false, onClick = {}),
            negativeButton = null,
            positiveButton = ButtonState(text = stringRes(DesignR.string.general_back), onClick = back),
            onBack = back,
        )
        compose.setContent { ZcashTheme(appearanceMode = AppearanceMode.DARK) { ABContactView(state) } }

        capture()
        compose.onNodeWithText("Contact saved", ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithTag(ABContactTag.CONTACT_NAME_FIELD).assertIsNotEnabled()
        compose.onNodeWithTag(ABContactTag.DELETE_BUTTON).assertDoesNotExist()
        compose.onNodeWithText("Back", ignoreCase = true).assertIsDisplayed()
        compose.onNodeWithTag(ABContactTag.SAVE_BUTTON).performClick()
        compose.runOnIdle { assertEquals(1, exits) }
    }

    private fun capture() {
        val output = System.getProperty("private.review.captureDir")?.let(::File) ?: return
        output.mkdirs()
        File(output, "contact-saved.png").outputStream().use { stream ->
            check(compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, stream))
        }
    }
}
