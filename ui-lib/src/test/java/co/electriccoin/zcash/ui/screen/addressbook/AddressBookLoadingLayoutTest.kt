package co.electriccoin.zcash.ui.screen.addressbook

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AddressBookLoadingLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun recipientEntryActionsOpenWhileContactsLoad() {
        var manualEntry = 0
        val state = AddressBookState(
            info = null,
            title = stringRes(R.string.addressBook_selectRecipient),
            items = emptyList(),
            isLoading = true,
            onBack = {},
            scanButton = ButtonState(text = stringRes(R.string.addressBook_scanAddress), onClick = {}),
            manualButton = ButtonState(text = stringRes(R.string.addressBook_manualEntry), onClick = { manualEntry++ }),
        )
        compose.setContent {
            ZcashTheme { AddressBookView(state, showRecipientEntryWhileLoading = true) }
        }
        compose.onNodeWithTag(AddressBookTag.ADD_CONTACT).assertIsDisplayed().performClick()
        compose.onNodeWithTag(AddressBookTag.SCAN_ENTRY).assertIsDisplayed()
        compose.onNodeWithTag(AddressBookTag.MANUAL_ENTRY).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, manualEntry) }
    }
}
