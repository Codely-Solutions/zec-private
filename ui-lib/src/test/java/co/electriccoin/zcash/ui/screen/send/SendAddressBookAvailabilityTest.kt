package co.electriccoin.zcash.ui.screen.send

import android.content.pm.PackageManager
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsEnabled
import cash.z.ecc.android.sdk.type.AddressType
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.screen.send.model.AmountField
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.view.SendButton
import co.electriccoin.zcash.ui.screen.send.view.ShieldedMaxButton
import androidx.compose.ui.semantics.SemanticsActions
import io.mockk.every
import io.mockk.mockk
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.unit.dp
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

    @Test
    fun hiddenBalancesRemoveMaxAndRejectADelayedTap() {
        var visible by mutableStateOf(false)
        var taps = 0
        compose.setContent {
            ZcashTheme(balancesAvailable = visible) { ShieldedMaxButton { taps++ } }
        }
        val label = RuntimeEnvironment.getApplication().getString(R.string.private_max_review)
        val max = compose.onNodeWithText(label)
        max.assertDoesNotExist()
        compose.runOnIdle { visible = true }
        val stale = checkNotNull(max.fetchSemanticsNode().config[SemanticsActions.OnClick].action)
        max.assertIsDisplayed().performClick()
        compose.runOnIdle { visible = false }
        max.assertDoesNotExist()
        compose.runOnIdle {
            stale()
            assertEquals(1, taps)
        }
    }

    @Test
    fun reviewKeepsExactUnitsAndMemoAndWaitsForTheActiveProposal() {
        var busy by mutableStateOf(true)
        val wallet = mockk<ZodlAccount> { every { canSpend(any()) } returns true }
        val drafts = mutableListOf<cash.z.ecc.android.sdk.model.ZecSend>()
        compose.setContent {
            ZcashTheme(balancesAvailable = false) {
                SendButton(
                    AmountState.Valid(stringRes("1.00000001"), stringRes(""), AmountField.ZEC, Zatoshi(100000001)),
                    MemoState.new("reference"),
                    { drafts.add(it) },
                    RecipientAddressState("recipient", AddressType.Unified),
                    wallet,
                    preparing = busy,
                )
            }
        }
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).assertIsNotEnabled()
        compose.runOnIdle { busy = false }
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).performClick()
        compose.runOnIdle {
            assertEquals(Zatoshi(100000001), drafts.single().amount)
            assertEquals("reference", drafts.single().memo.value)
            assertEquals("recipient", drafts.single().destination.address)
        }
    }

    @Test
    fun publicMemoNeedsAnExplicitDiscardBeforeReview() {
        var memo by mutableStateOf(MemoState.new("reference"))
        val wallet = mockk<ZodlAccount> { every { canSpend(any()) } returns true }
        compose.setContent {
            ZcashTheme {
                Column {
                    co.electriccoin.zcash.ui.screen.send.view.PublicMemoConflict { memo = MemoState.new("") }
                    SendButton(
                        AmountState.Valid(stringRes("1"), stringRes(""), AmountField.ZEC, Zatoshi(100000000)),
                        memo,
                        {},
                        RecipientAddressState("recipient", AddressType.Transparent),
                        wallet,
                    )
                }
            }
        }
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).assertIsNotEnabled()
        compose.onNodeWithText("Discard memo").performClick()
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).assertIsEnabled()
    }

    @Test
    fun interruptedAddressCheckRetriesTheDisplayedInput() {
        val retries = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                SendFormAddressTextField(
                    sendAddressBookState =
                        SendAddressBookState(SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK, false) {},
                    hasCameraFeature = false,
                    onQrScannerOpen = {},
                    recipientAddressState =
                        RecipientAddressState("recipient", AddressType.Invalid(), checkUnavailable = true),
                    setRecipientAddress = { retries.add(it) }
                )
            }
        }
        compose.onNodeWithText("Check address again").performClick()
        compose.runOnIdle { assertEquals(listOf("recipient"), retries) }
    }

    @Test
    fun pqRecipientShowsMinimumAndPublicPaymentNotice() {
        var value by mutableStateOf(56L)
        val wallet = mockk<ZodlAccount> { every { canSpend(any()) } returns true }
        compose.setContent {
            ZcashTheme {
                Column {
                    SendButton(
                        AmountState.Valid(stringRes("0.000000$value"), stringRes(""), AmountField.ZEC, Zatoshi(value)),
                        MemoState.new(""),
                        { error("unexpected click") },
                        RecipientAddressState("recipient", AddressType.Unified, isPqOnly = true),
                        wallet
                    )
                }
            }
        }
        compose.onNodeWithText("Send at least", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).assertIsNotEnabled()
        compose.runOnIdle { value = 57L }
        compose.onNodeWithText("payment amount public", substring = true).assertIsDisplayed()
        compose.onNodeWithTag(SendTag.SEND_FORM_BUTTON).assertIsEnabled()
    }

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
        var imports = 0
        var mode by mutableStateOf(SendAddressBookState.Mode.PICK_FROM_ADDRESS_BOOK)
        val actions = mutableListOf<SendAddressBookState.Mode>()
        val context = RuntimeEnvironment.getApplication()
        compose.setContent {
            ZcashTheme {
                SendFormAddressTextField(
                    sendAddressBookState = SendAddressBookState(mode, false) { actions += mode },
                    hasCameraFeature = hasCamera,
                    onQrScannerOpen = { imports++ },
                    recipientAddressState = RecipientAddressState.new(""),
                    setRecipientAddress = {},
                )
            }
        }

        val addressBook = compose.onNodeWithTag(SendTag.SEND_ADDRESS_BOOK_BUTTON)
        val scanner = compose.onNodeWithTag(SendTag.SEND_SCAN_BUTTON)
        fun checkTargets(tag: String) {
            val contact = addressBook.getUnclippedBoundsInRoot()
            val qr = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()
            for (target in listOf(contact, qr)) {
                assertTrue(target.right - target.left >= 48.dp, target.toString())
                assertTrue(target.bottom - target.top >= 48.dp, target.toString())
            }
            assertTrue(contact.right <= qr.left || qr.right <= contact.left)
        }
        scanner.assertDoesNotExist()
        checkTargets(SendTag.SEND_IMPORT_BUTTON)
        val openImage = compose.onNodeWithTag(SendTag.SEND_IMPORT_BUTTON)
        openImage.assertIsDisplayed().assertContentDescriptionEquals(context.getString(R.string.scan_open_qr_image))
            .performClick()
        assertEquals(1, imports)
        addressBook.assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.send_address_book_content_description))
            .performClick()
        compose.runOnIdle { mode = SendAddressBookState.Mode.ADD_TO_ADDRESS_BOOK }
        addressBook.assertContentDescriptionEquals(context.getString(R.string.addressBook_addNewContact)).performClick()
        compose.runOnIdle {
            assertEquals(SendAddressBookState.Mode.entries.toList(), actions.toList())
            hasCamera = true
        }
        openImage.assertDoesNotExist()
        checkTargets(SendTag.SEND_SCAN_BUTTON)
        scanner.assertIsDisplayed()
        addressBook.assertIsDisplayed()
    }
}
