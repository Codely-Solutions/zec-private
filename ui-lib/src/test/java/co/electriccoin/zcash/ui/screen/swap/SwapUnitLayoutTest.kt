package co.electriccoin.zcash.ui.screen.swap

import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import kotlin.time.Instant
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import co.electriccoin.zcash.ui.design.component.AssetCardState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiAssetCard
import co.electriccoin.zcash.ui.design.util.stringRes
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.swap.ui.SwapAmountTextField
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
class SwapUnitLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun sharedDepositDistinguishesQuoteFromMinimumAndIncludesTheTimeZone() {
        val caption = RuntimeEnvironment.getApplication().getString(
            R.string.swap_to_zec_share_text, "0.5", "BTC", "Bitcoin", "ZEC", "0.49999", "2027-01-01 00:00:00"
        )
        kotlin.test.assertTrue("0.5 BTC" in caption && "0.49999 BTC" in caption)
        kotlin.test.assertTrue("2027-01-01 00:00:00 UTC" in caption && "Bitcoin" in caption)
    }

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun savedRecipientShowsItsNetworkAndOnlyThePaymentAddressUntilRemoved() {
        val address = "1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu"
        val contact = EnhancedABContact(
            contact = AddressBookContact(
                name = "Alice",
                address = "bitcoin:$address",
                lastUpdated = Instant.fromEpochMilliseconds(0),
                chain = "btc"
            ),
            blockchain = SwapAssetTestFixture.blockchain("btc")
        )
        val location = mutableStateOf(SwapState.AddressLocation.TOP)
        val saved = mutableStateOf(true)
        compose.setContent {
            val chip = if (saved.value) contact.savedRecipient(true) { saved.value = false } else null
            ZcashTheme {
                val state = SwapState.previewViewOnly.copy(addressContact = chip, addressLocation = location.value)
                SwapView(state, ZashiMainTopAppBarStateFixture.new())
            }
        }
        val destination = compose.onNodeWithText("BTC\n$address")
        destination.performScrollTo().assertIsDisplayed()
        val refund = compose.onNodeWithText("Alice").performScrollTo()
        assertEquals(
            "Quitar dirección de reembolso",
            refund.fetchSemanticsNode().config[SemanticsActions.OnClick].label
        )
        compose.runOnIdle { location.value = SwapState.AddressLocation.BOTTOM }
        val selected = compose.onNodeWithText("Alice").performScrollTo()
        assertEquals("Quitar destinatario", selected.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        selected.performClick()
        destination.assertDoesNotExist()
    }

    @Test
    fun changedQuoteExplainsTheRetryAboveTheButton() {
        var taps = 0
        val form = SwapState.previewViewOnly.copy(
            infoFooter = stringRes(R.string.private_quote_changed),
            primaryButton = ButtonState(text = stringRes("Retry quote"), onClick = { taps++ }),
        )
        compose.setContent {
            ZcashTheme { SwapView(form, ZashiMainTopAppBarStateFixture.new()) }
        }
        val notice = RuntimeEnvironment.getApplication().getString(R.string.private_quote_changed)
        compose.onNodeWithText(notice).performScrollTo().assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("Retry quote").performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, taps) }
    }

    @Test
    fun assetPickerHonorsDisabledStateForCachedAndLoadingCards() {
        var picks = 0
        val card = mutableStateOf<AssetCardState>(AssetCardState.Loading(false) { picks++ })
        compose.setContent {
            ZcashTheme { ZashiAssetCard(card.value, Modifier.testTag("picker")) }
        }
        val target = compose.onNodeWithTag("picker")
        target.performTouchInput { click() }
        compose.runOnIdle {
            card.value = AssetCardState.Data(token = stringRes("BTC"), isEnabled = false, onClick = { picks++ })
        }
        target.performTouchInput { click() }
        compose.runOnIdle {
            assertEquals(0, picks)
            card.value = AssetCardState.Loading(true) { picks++ }
        }
        val action = RuntimeEnvironment.getApplication().getString(R.string.swap_select_token)
        compose.onNodeWithContentDescription(action).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, picks) }
    }

    @Test
    fun currencySwitchAnnouncesItsTargetAndDisabledState() {
        var changes = 0
        var visits = 0
        val spendable = ButtonState(stringRes("Disponible"), onClick = { visits++ })
        val field = SwapState.previewViewOnly.amountTextField.copy(max = spendable)
        val current = mutableStateOf(field.copy(onSwapChange = { changes++ }))
        compose.setContent { ZcashTheme { SwapAmountTextField(current.value) } }
        val context = RuntimeEnvironment.getApplication()
        compose.onNodeWithContentDescription(context.getString(R.string.swap_enter_usd))
            .assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, changes)
            current.value = current.value.copy(enterFiat = false, isSwapChangeEnabled = false)
        }
        compose.onNodeWithContentDescription(context.getString(R.string.swap_enter_token))
            .assertIsDisplayed().assertIsNotEnabled()
        val balance = compose.onNodeWithText("Disponible")
        balance.assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, visits)
            current.value = current.value.copy(max = spendable.copy(isEnabled = false))
        }
        balance.assertIsNotEnabled()
    }
}
