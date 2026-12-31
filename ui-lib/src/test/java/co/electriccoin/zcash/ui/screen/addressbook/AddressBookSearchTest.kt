package co.electriccoin.zcash.ui.screen.addressbook

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapBlockchain
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ContactListItemState
import co.electriccoin.zcash.ui.design.component.listitem.ZashiContactListItem
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w400dp-h840dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AddressBookSearchTest {
    @get:Rule
    val ui = createComposeRule()

    @Test
    fun initialsKeepWholeCharactersAndNameSearchNeverChangesTheAddress() {
        val name = "\uD83D\uDE80  Lu\u0301cia"
        val address = "u1Example"
        val contact = EnhancedABContact(
            AddressBookContact(name, address, kotlin.time.Instant.fromEpochSeconds(0), null), null
        ).row {}
        assertEquals(imageRes("\uD83D\uDE80L"), contact.state.bigIcon)
        val contacts = listOf(contact)
        fun results(query: String) =
            contacts.matchingRecipients(query) { if (it == contact.state.name) name else "" }
        assertEquals(contacts, results("LUCIA"))
        assertEquals(contacts, results("Lúcia"))
        assertEquals(contacts, results("u1Example"))
        assertTrue(results("u1example").isEmpty())
        assertTrue(results("u1Éxample").isEmpty())
    }

    @Test
    fun searchingForMinjiDoesNotMatchMinjinThroughAnIncompleteSyllable() {
        val name = "민진"
        val contact = EnhancedABContact(
            AddressBookContact(name, "u1Example", kotlin.time.Instant.fromEpochSeconds(0), null), null
        ).row {}
        val contacts = listOf(contact)
        fun results(query: String) =
            contacts.matchingRecipients(query) { if (it == contact.state.name) name else "" }
        assertTrue(results("민지").isEmpty())
        assertEquals(contacts, results("민진"))
    }

    @Test
    fun theMiddleShortenedAddressKeepsItsLastCharactersOnNarrowRows() {
        val address = "u1abcdefgh" + "example".repeat(12) + "lastdigits"
        val contact = ContactListItemState(
            imageRes("\uD83D\uDE80M"), null, false, stringRes("Alex"), stringResByAddress(address), onClick = {}
        )
        ui.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                ZcashTheme { ZashiContactListItem(contact, Modifier.width(290.dp)) }
            }
        }
        val initials = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("\uD83D\uDE80M", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(initials) }
        assertFalse(initials.single().hasVisualOverflow)
        val layouts = mutableListOf<TextLayoutResult>()
        ui.onNodeWithText("u1abcdefgh...lastdigits", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 1)
        assertFalse(layout.hasVisualOverflow)
        assertEquals(layout.layoutInput.text.length, layout.getLineEnd(layout.lineCount - 1, visibleEnd = true))
    }

    @Test
    fun walletPickerRejectsRemovedSelectedOrRotatedReceivers() {
        val shown = EditAccountFixtures.viewOnly().copy(isSelected = false)
        val other = EditAccountFixtures.zodl().copy(isSelected = false, unifiedAddress = shown.unifiedAddress)
        val payer = other.copy(isSelected = true)
        assertTrue(listOf(payer, shown).hasRecipient(shown))
        assertFalse(listOf(shown).hasRecipient(shown))
        assertFalse(listOf(other).hasRecipient(shown))
        assertFalse(listOf(shown.copy(isSelected = true)).hasRecipient(shown))
        assertFalse(listOf(payer, shown.copy(unifiedAddress = "rotated")).hasRecipient(shown))
        assertFalse(null.hasRecipient(shown))
    }

    @Test
    fun matchesHiddenAddressWithoutChangingSelectionOrKeepingQueryAcrossVisits() {
        val visit = mutableStateOf(Any())
        val chosen = mutableListOf<String>()
        fun row(name: String, address: String) = AddressBookItem.Contact(
            address,
            ContactListItemState(
                imageRes(name.take(1)), null, false, stringRes(name),
                stringResByAddress(if (address == "prefixHiddenSuffix") "prefix…Suffix" else address)
            ) { chosen.add(address) }
        )
        val state = AddressBookState(
            info = null,
            title = stringRes("Recipients"),
            items = listOf(
                AddressBookItem.Title(stringRes("Accounts")),
                row("Savings", "prefixHiddenSuffix"),
                AddressBookItem.Title(stringRes("Contacts")),
                row("Alice", "another")
            ),
            isLoading = false,
            onBack = {},
            scanButton = ButtonState(text = stringRes("Scan")),
            manualButton = ButtonState(text = stringRes("Add"))
        )
        val current = mutableStateOf(state.copy(items = emptyList(), isLoading = true))
        ui.setContent { ZcashTheme { AddressBookView(current.value, visit.value) } }
        val loading = ui.onNodeWithText("Loading saved contacts", substring = true)
        loading.assertExists()
        ui.runOnIdle { current.value = current.value.copy(items = state.items.take(2)) }
        ui.onNodeWithText("Savings").assertExists()
        ui.onNode(hasSetTextAction()).performTextReplacement("Alice")
        loading.assertExists()
        ui.onNodeWithText("No matches").assertDoesNotExist()
        ui.runOnIdle { current.value = state }
        loading.assertDoesNotExist()
        ui.onNode(hasText("Alice") and hasText("another") and hasClickAction()).assertExists()
        ui.onNodeWithContentDescription("Alice").assertDoesNotExist()
        val search = ui.onNode(hasSetTextAction())
        search.performTextReplacement(" Hidden ")
        ui.onNodeWithText("Contacts").assertDoesNotExist()
        ui.onNodeWithText("Savings").performClick()
        assertEquals(listOf("prefixHiddenSuffix"), chosen)
        search.performTextReplacement("aLI")
        ui.onNodeWithText("Accounts").assertDoesNotExist()
        ui.onNodeWithText("Alice").performClick()
        assertEquals(listOf("prefixHiddenSuffix", "another"), chosen)
        search.performTextReplacement("hidden")
        ui.onNodeWithText("No matches").assertExists()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNodeWithText("Savings").assertExists()
        search.performTextReplacement("missing")
        ui.runOnIdle { visit.value = Any() }
        ui.onNodeWithText("Alice").assertExists()
        ui.onNodeWithContentDescription("Clear search").assertDoesNotExist()
        val ethereum = SwapBlockchain("eth", stringRes("Ethereum"), imageRes("E"))
        fun saved(network: SwapBlockchain?, destination: String) = EnhancedABContact(
            AddressBookContact("Alex", destination, kotlin.time.Instant.fromEpochSeconds(0), network?.chainTicker),
            network,
        ).row { chosen.add(destination) }
        ui.runOnIdle {
            current.value = state.copy(items = listOf(saved(ethereum, "0xfirst"), saved(null, "u1second")))
        }
        search.performTextReplacement("eTHereUm")
        ui.onNode(hasText("Alex") and hasText("Ethereum") and hasClickAction()).performClick()
        assertEquals("0xfirst", chosen.last())
        ui.onNodeWithText("u1second").assertDoesNotExist()
        ui.onNodeWithContentDescription("Clear search").performClick()
        ui.onNode(hasText("Alex") and hasText("Zcash") and hasClickAction()).assertExists()
        ui.onNode(hasText("Alex") and hasText("u1second") and hasClickAction()).performClick()
        assertEquals("u1second", chosen.last())
    }
}
