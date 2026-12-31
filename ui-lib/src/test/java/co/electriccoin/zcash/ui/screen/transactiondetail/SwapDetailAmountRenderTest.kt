package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailState
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailView
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailInfoRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.infoitems.TransactionDetailSwapStatusRowState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendShielded
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwap
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwapState
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.component.SwapQuoteHeaderState
import co.electriccoin.zcash.ui.design.component.SwapTokenAmountState
import co.electriccoin.zcash.ui.design.component.ZashiSwapQuoteHeader
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapDetailAmountRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun headerKeepsTheOutputCurrencyWithTheAmountUntilHidden() {
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val state = TransactionDetailHeaderState(
            title = stringRes("Output"),
            amount = stringRes("100"),
            icons = listOf(imageRes(R.drawable.ic_chain_placeholder)),
            ticker = "USDC",
        )
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                androidx.compose.runtime.CompositionLocalProvider(
                    co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable provides visible.value
                ) { TransactionDetailHeader(state) }
            }
        }
        compose.onNodeWithText("100 USDC").assertIsDisplayed()
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("100", substring = true).assertDoesNotExist()
        compose.onNodeWithText("USDC", substring = true).assertDoesNotExist()
    }

    @Test
    fun missingFiatKeepsTheTokenAmountAndKnownZeroFiatVisible() {
        val tokenIcon = imageRes(R.drawable.ic_chain_placeholder)
        val observed = SwapTokenAmountState(
            amount = stringRes("0.5"),
            fiatAmount = null,
            token = stringRes("ZEC"),
            chain = stringRes("Zcash"),
            bigIcon = tokenIcon,
            smallIcon = tokenIcon,
        )
        val zero = observed.copy(amount = stringRes("0"), fiatAmount = stringRes("$0.00"), token = stringRes("USDC"))
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                ZashiSwapQuoteHeader(state = SwapQuoteHeaderState(from = observed, to = zero))
            }
        }

        compose.onNodeWithText("0.5").assertIsDisplayed()
        compose.onNodeWithText("$0.00").assertIsDisplayed()
    }

    @Test
    fun missingRecipientStillAllowsTransactionDetails() {
        val state = SendShieldStateFixture.new(contact = null).copy(
            address = null,
            onTransactionAddressClick = null,
            note = stringRes("Stored note"),
            transactionId = stringRes("synthetic ID"),
        )
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) { SendShielded(state) }
        }
        compose.onNodeWithText("Sent to").assertDoesNotExist()
        compose.onNodeWithText("Stored note").assertIsDisplayed()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Transaction ID").assertIsDisplayed()
        compose.onNodeWithText("Sent to").assertDoesNotExist()
    }

    @Test
    fun incompleteWalletRecordShowsReloadBesideTheWarning() {
        var clicks = 0
        val receipt = TransactionDetailState(
            onBack = {},
            bookmarkButton = null,
            header = TransactionDetailHeaderState(
                title = stringRes("Sent"),
                amount = stringRes("1"),
                icons = listOf(imageRes(R.drawable.ic_chain_placeholder)),
            ),
            info = SendShieldStateFixture.new(contact = null).copy(address = null, onTransactionAddressClick = null),
            errorFooter = null,
            infoFooter = null,
            primaryButton = null,
            secondaryButton = null,
        ).withDetailRetry { clicks++ }
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) { TransactionDetailView(receipt, null) }
        }
        compose.onNodeWithText("one-time swap address", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Reload details").assertIsDisplayed().performClick()
        kotlin.test.assertEquals(1, clicks)
    }

    @Test
    fun incompleteReceiptLeadsWithTheWarningAndKeepsTheSavedAmountInMore() {
        val warning = co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper().getMessage(
            null, refreshFailed = true, savedStatus = SwapStatus.INCOMPLETE_DEPOSIT,
        )
        var refreshes = 0
        val receipt = savedReceipt(warning) { refreshes++ }
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) { SwapDetailView(receipt, null) }
        }
        compose.onNodeWithText("Tap Refresh status", substring = true).assertIsDisplayed()
        compose.onNodeWithText("12.345", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Refresh status").assertIsDisplayed().performClick()
        compose.runOnIdle { kotlin.test.assertEquals(1, refreshes) }
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Saved output").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("12.345 ZEC").performScrollTo().assertIsDisplayed()
    }

    private fun savedReceipt(
        warning: co.electriccoin.zcash.ui.design.component.ZashiMessageState?,
        refresh: () -> Unit,
    ): SwapDetailState {
        val row = TransactionDetailInfoRowState(stringRes("Date"), stringRes("Today").withStyle())
        return SwapDetailState(
            transactionHeader = TransactionDetailHeaderState(
                title = stringRes("Swap incomplete"),
                amount = stringRes("12.345"),
                icons = listOf(imageRes(R.drawable.ic_chain_placeholder)),
            ),
            quoteHeader = SwapQuoteHeaderState(null, null),
            status = TransactionDetailSwapStatusRowState(stringRes("Saved status"), SwapStatus.INCOMPLETE_DEPOSIT),
            depositTo = null,
            recipient = row,
            outputDetail = TransactionDetailInfoRowState(
                title = stringRes("Saved output"),
                message = stringRes("12.345 ZEC").withStyle(),
            ),
            maxSlippage = row,
            timestamp = row,
            message = warning,
            errorFooter = null,
            infoFooter = null,
            primaryButton = null,
            onBack = {},
            refresh = co.electriccoin.zcash.ui.design.component.ButtonState(
                text = stringRes("Refresh status"),
                onClick = refresh,
            ),
            showLiveDetails = false,
        )
    }

    @Test
    fun payoutWarningStaysVisibleWhileTheWalletChecksAgain() {
        val saved = savedReceipt(co.electriccoin.zcash.ui.common.mapper.unconfirmedPayout()) {}
        val checking = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            val receipt = saved.copy(
                status = TransactionDetailSwapStatusRowState(stringRes("Status"), SwapStatus.PROCESSING),
                refresh = saved.refresh?.copy(isEnabled = !checking.value),
                infoFooter = if (checking.value) stringRes(R.string.private_swap_refreshing)
                    else stringRes(R.string.private_payout_checked, stringRes("12:30")),
                showLiveDetails = true,
            )
            ZcashTheme(appearanceMode = AppearanceMode.DARK) { SwapDetailView(receipt, null) }
        }
        compose.onNodeWithText("Payout unconfirmed").assertIsDisplayed()
        compose.onNodeWithText("12.345", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Refreshing status…").assertIsDisplayed()
        compose.onNodeWithText("Refresh status").assertIsNotEnabled()
        compose.runOnIdle { checking.value = false }
        compose.onNodeWithText("Wallet checked 12:30", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Refresh status").assertIsEnabled()
        compose.onNodeWithText("Payout unconfirmed").assertIsDisplayed()
    }

    @Test
    fun offlineDepositExplainsHowToRefreshWithoutExpandingDetails() {
        val warning = co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper().getMessage(
            null,
            refreshFailed = true,
            savedStatus = co.electriccoin.zcash.ui.common.model.SwapStatus.INCOMPLETE_DEPOSIT,
        )
        val icon = imageRes(R.drawable.ic_chain_placeholder)
        val token = SwapTokenAmountState(
            amount = stringRes("0.5"),
            fiatAmount = null,
            token = stringRes("ZEC"),
            chain = stringRes("Zcash"),
            bigIcon = icon,
            smallIcon = icon,
        )
        val quote = SwapQuoteHeaderState(token, token.copy(amount = stringRes("2.35"), token = stringRes("USDC")))
        swap(null, message = warning, incompleteQuote = quote)
        compose.onNodeWithText("Tap Refresh status", substring = true).assertIsDisplayed()
        compose.onNodeWithText("2.35", substring = true).assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("2.35", substring = true).assertIsDisplayed()
    }

    @Test
    fun missingSwapDepositStillShowsPaymentStatus() {
        swap(null)
        compose.onNodeWithText("Deposit · Do not reuse").assertDoesNotExist()
        compose.onNodeWithText("Status").assertIsDisplayed()
        compose.onNodeWithText("Sent to").assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Transaction ID").assertIsDisplayed()
        compose.onNodeWithText("Recipient").assertDoesNotExist()
    }

    @Test
    fun historicalDepositCannotBeCopied() {
        swap("old deposit")
        compose.onNodeWithText("Deposit · Do not reuse").assertIsDisplayed()
        compose.onNodeWithText("old deposit").assertIsDisplayed().assertHasNoClickAction()
    }

    @Test
    fun uncheckedPaymentShowsItsOwnStatusInsteadOfPending() {
        swap(null, "Unverified")
        compose.onNodeWithText("Unverified").assertIsDisplayed()
    }

    @Test
    fun diagnosticsAreAvailableOnlyAfterExpandingPaymentDetails() {
        var clicked = false
        swap(null, diagnostics = co.electriccoin.zcash.ui.design.component.ButtonState(
            text = stringRes("Export diagnostics"), onClick = { clicked = true },
        ))
        compose.onNodeWithText("Export diagnostics").assertDoesNotExist()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Export diagnostics").performClick()
        compose.runOnIdle { check(clicked) }
    }

    @Test
    fun refundIsVisibleBeforeExpandingLinkedPaymentDetails() {
        swap(null, refund = "0.01234 ZEC")
        compose.onNodeWithText("0.01234 ZEC").assertIsDisplayed()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("0.01234 ZEC").assertIsDisplayed()
    }

    private fun swap(
        deposit: String?,
        label: String? = null,
        refund: String? = null,
        diagnostics: co.electriccoin.zcash.ui.design.component.ButtonState? = null,
        message: co.electriccoin.zcash.ui.design.component.ZashiMessageState? = null,
        incompleteQuote: SwapQuoteHeaderState? = null,
    ) {
        val state = SendSwapState(
            status = when {
                refund != null -> SwapStatus.REFUNDED
                incompleteQuote != null -> SwapStatus.INCOMPLETE_DEPOSIT
                else -> SwapStatus.PENDING
            },
            diagnostics = diagnostics,
            pendingLabel = label?.let { stringRes(it) },
            message = message,
            quoteHeader = incompleteQuote ?: SwapQuoteHeaderState(from = null, to = null),
            depositAddress = deposit?.let { stringRes(it).withStyle() },
            totalFees = null,
            recipientAddress = null,
            transactionId = stringRes("synthetic ID"),
            refundedAmount = refund?.let { stringRes(it) },
            onTransactionIdClick = {},
            onRecipientAddressClick = null,
            maxSlippage = null,
            note = null,
            isSlippageRealized = false,
            isPending = true,
            completedTimestamp = stringRes("Pending"),
        )
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) { SendSwap(state) }
        }
    }
}
