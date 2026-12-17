package co.electriccoin.zcash.ui.screen.send

import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import co.electriccoin.zcash.ui.screen.send.view.SendFormAddressTextField
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.Shadows.shadowOf
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendAddressBookAvailabilityTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun sendScannerRequiresABackCamera() {
        val packageManager = RuntimeEnvironment.getApplication().packageManager
        val features = shadowOf(packageManager)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA, false)
        assertFalse(packageManager.hasSendScanCamera())

        features.setSystemFeature(PackageManager.FEATURE_CAMERA, true)
        assertTrue(packageManager.hasSendScanCamera())
    }

    @Test
    fun addressBookRemainsUsableWithoutACameraAndAnnouncesItsCurrentAction() {
        var hasCamera by mutableStateOf(false)
        var mode by mutableStateOf(SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK)
        val actions = mutableListOf<SendAddressBookState.Mode>()
        val context = RuntimeEnvironment.getApplication()
        compose.setContent {
            ZcashTheme {
                SendFormAddressTextField(
                    sendAddressBookState = SendAddressBookState(mode, false) { actions += mode },
                    hasCameraFeature = hasCamera,
                    onQrScannerOpen = {},
                    recipientAddressState = RecipientAddressState.new(""),
                    setRecipientAddress = {},
                )
            }
        }

        val addressBook = compose.onNodeWithTag(SendTag.SEND_ADDRESS_BOOK_BUTTON)
        val scanner = compose.onNodeWithTag(SendTag.SEND_SCAN_BUTTON)
        scanner.assertDoesNotExist()
        addressBook.assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.send_address_book_content_description))
            .performClick()
        compose.runOnIdle { mode = SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK }
        addressBook.assertContentDescriptionEquals(context.getString(R.string.addressBook_addNewContact)).performClick()
        compose.runOnIdle {
            assertEquals(SendAddressBookState.Mode.entries.toList(), actions.toList())
            hasCamera = true
        }
        scanner.assertIsDisplayed()
        addressBook.assertIsDisplayed()
    }
}
