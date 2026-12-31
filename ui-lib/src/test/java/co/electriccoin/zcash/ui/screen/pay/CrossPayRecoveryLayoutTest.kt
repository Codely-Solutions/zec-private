package co.electriccoin.zcash.ui.screen.pay

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.performSemanticsAction
import co.electriccoin.zcash.ui.common.model.AddressBookContact
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import kotlin.time.Instant
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.repository.DEFAULT_SLIPPAGE
import co.electriccoin.zcash.ui.common.repository.SwapAssetsUnavailableException
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
class CrossPayRecoveryLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun missingPriceShowsUnavailableAndOffersRetry() {
        var retries = 0
        val input = form()
        val actions = callbacks.copy(onTryAgainClick = { retries++ })
        val state = ExactOutputVMMapper().createState(input, actions)
        compose.setContent {
            ZcashTheme {
                PayView(state, BalanceWidgetState.emptyPreview, ZashiMainTopAppBarStateFixture.new())
            }
        }
        val context = RuntimeEnvironment.getApplication()
        val help = context.getString(co.electriccoin.zcash.ui.R.string.crosspay_help_action)
        compose.onNodeWithContentDescription(help).assertIsDisplayed()
        val missing = context.getString(R.string.fiat_currency_conversion_rate_unavailable)
        compose.onNodeWithText(missing).performScrollTo().assertIsDisplayed()
        val retry = context.getString(R.string.disconnectHWWallet_tryAgain)
        compose.onNodeWithText(retry).performScrollTo().assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }

    private fun form() =
        InternalStateImpl(
            address = "",
            selectedABContact = null,
            asset = null,
            amount = NumberTextFieldInnerState.fromAmount(BigDecimal.ONE),
            fiatAmount = NumberTextFieldInnerState(),
            slippage = DEFAULT_SLIPPAGE,
            isRequestingQuote = false,
            account = null,
            swapAssets = SwapAssetTestFixture.assetsData(data = emptyList(), error = SwapAssetsUnavailableException()),
            isEphemeralAddressLocked = false,
        )

    @Test
    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    fun backspaceRemovesTheSavedContactOnceFromTheFocusedEmptyAddress() {
        val address = "1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu"
        val recipient = EnhancedABContact(
            contact = AddressBookContact(
                name = "Alice",
                address = address,
                lastUpdated = Instant.fromEpochMilliseconds(0),
                chain = "btc"
            ),
            blockchain = SwapAssetTestFixture.blockchain("btc")
        )
        var removals = 0
        val input = mutableStateOf(form().copy(selectedABContact = recipient, isRequestingQuote = true))
        val actions = callbacks.copy(onDeleteSelectedContactClick = {
            removals++
            input.value = input.value.copy(selectedABContact = null)
        })
        compose.setContent {
            ZcashTheme {
                val state = ExactOutputVMMapper().createState(input.value, actions)
                PayView(state, BalanceWidgetState.emptyPreview, ZashiMainTopAppBarStateFixture.new())
            }
        }
        val destination = compose.onNodeWithText("BTC\n$address")
        destination.performScrollTo().assertIsDisplayed()
        val contact = compose.onNodeWithText("Alice")
        contact.assertIsNotEnabled()
        assertEquals(null, contact.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        compose.runOnIdle { input.value = input.value.copy(isRequestingQuote = false) }
        assertEquals("Quitar destinatario", contact.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        val field = compose.onAllNodes(hasSetTextAction())[0]
        field.performScrollTo().performSemanticsAction(SemanticsActions.RequestFocus).assertIsFocused()
        field.performKeyInput { pressKey(Key.Backspace) }
        compose.runOnIdle { assertEquals(1, removals) }
        destination.assertDoesNotExist()
    }

    private val callbacks =
        ExactOutputStateCallbacks(
            onBack = {},
            onSwapInfoClick = {},
            onSwapAssetPickerClick = {},
            onSlippageClick = {},
            onRequestSwapQuoteClick = { _, _, _ -> },
            onTryAgainClick = {},
            onAddressChange = {},
            onTextFieldChange = { _, _, _ -> },
            onQrCodeScannerClick = {},
            onAddressBookClick = {},
            onDeleteSelectedContactClick = {},
        )
}
