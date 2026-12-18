package co.electriccoin.zcash.ui.screen.send

import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookActions
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookState
import co.electriccoin.zcash.ui.screen.scan.hasScanCamera
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import co.electriccoin.zcash.ui.screen.send.view.SendFormAddressTextField
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SendAddressBookAvailabilityTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun frontOnlyDeviceOffersManualEntryWithoutScan() = checkContactActions(false)

    @Test
    fun rearCameraAllowsScanAsWellAsManualEntry() = checkContactActions(true)

    private fun checkContactActions(rearCamera: Boolean) {
        val features = shadowOf(RuntimeEnvironment.getApplication().packageManager)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA, rearCamera)
        val events = mutableListOf<String>()
        val state = AddressBookState(
            info = null,
            title = stringRes("Contacts"),
            items = emptyList(),
            isLoading = false,
            onBack = {},
            manualButton = ButtonState(text = stringRes("Manual"), onClick = { events.add("Manual") }),
            scanButton = ButtonState(text = stringRes("Scan"), onClick = { events.add("Scan") })
        )
        compose.setContent {
            ZcashTheme { AddressBookActions(state) { events.add("Dismiss") } }
        }
        compose.onNodeWithText("Manual").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf("Dismiss", "Manual"), events) }
        if (rearCamera) {
            compose.onNodeWithText("Scan").assertIsDisplayed().performClick()
            compose.runOnIdle { assertEquals(listOf("Dismiss", "Scan"), events.takeLast(2)) }
        } else {
            compose.onNodeWithText("Scan").assertDoesNotExist()
        }
    }

    @Test
    fun sendScannerRequiresABackCamera() {
        val packageManager = RuntimeEnvironment.getApplication().packageManager
        val features = shadowOf(packageManager)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_ANY, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA_FRONT, true)
        features.setSystemFeature(PackageManager.FEATURE_CAMERA, false)
        assertFalse(packageManager.hasScanCamera())

        features.setSystemFeature(PackageManager.FEATURE_CAMERA, true)
        assertTrue(packageManager.hasScanCamera())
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
