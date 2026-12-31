package co.electriccoin.zcash.ui.screen.swap.quote

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ExactOutputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.poolProposal
import co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress
import io.mockk.every
import io.mockk.verify
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.IndependentPriceCheck
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import java.io.File
import java.math.BigDecimal
import co.electriccoin.zcash.ui.design.util.withStyle
import java.util.Locale
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The quote sheet's "Swap from" / "Pay from" row must name whichever account is selected, not a
 * hardcoded "Zodl" — a Ledger or Keystone account has to be named correctly. The row itself is
 * only shown for a cross-chain quote; a ZEC-to-ZEC on-ramp quote drops it entirely.
 *
 * Runs under Robolectric because [SwapQuoteVMMapper] resolves `FiatCurrency.USD.symbol`, which
 * needs the real ICU currency data that a plain JVM unit test does not have.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SwapQuoteVMMapperTest {
    @Test
    fun ordinaryMarketComparisonUsesOneRowWithDirectionalValueAndSourceHelp() {
        val cases = mapOf(
            "-0.255" to "0.26% less value",
            "0.25" to "0.25% more value",
            "-0.004" to "In line with market",
        )
        for ((difference, expected) in cases) {
            val check = IndependentPriceCheck.Compared(BigDecimal(difference), Long.MAX_VALUE, listOf("Kraken", "Orca"))
            val notice = mapPriceCheck(check)
            val row = requireNotNull(notice.detailItem)
            assertFalse(notice.showInline)
            kotlin.test.assertNull(notice.explanation)
            assertEquals("Market comparison", row.description.getString(RuntimeEnvironment.getApplication(), Locale.US))
            assertEquals(expected, (row.title as StyledStringResource.ByStringResource).resource
                .getString(RuntimeEnvironment.getApplication(), Locale.US))
            assertEquals(
                "Value received versus total spend, using prices from Kraken, Orca.",
                requireNotNull(row.help).text.getString(RuntimeEnvironment.getApplication(), Locale.US),
            )
        }
    }

    @Test
    fun poorAndUnavailableComparisonsUseTheirExistingNotices() {
        val check = IndependentPriceCheck.Compared(BigDecimal("-15"), Long.MAX_VALUE)
        val poor = mapPriceCheck(check)
        assertTrue(poor.showInline)
        assertTrue(poor.isWarning)
        kotlin.test.assertNull(poor.detailItem)
        assertEquals(R.string.private_price_poor, poor.label.resourceId())
        val unavailable = mapPriceCheck(IndependentPriceCheck.Unavailable)
        assertFalse(unavailable.isWarning)
        kotlin.test.assertNull(unavailable.detailItem)
        assertEquals(R.string.private_price_unavailable, unavailable.label.resourceId())
    }

    @Test
    fun outgoingPrivacyBadgeFollowsTheDeposit() {
        val quote = FakeSwapQuote(
            destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
            originAsset = SwapAssetTestFixture.zecAsset(),
            mode = SwapMode.EXACT_INPUT,
        )
        fun deposit(address: co.electriccoin.zcash.ui.common.model.SwapAddress) = mapper.createState(
            SwapQuoteInternalState(null, quote.copy(depositAddress = address), zashi()), {}, {}, {}
        )
        val public = deposit(co.electriccoin.zcash.ui.common.model.ZcashTransparentSwapAddress("public"))
        val shielded = deposit(co.electriccoin.zcash.ui.common.model.ZcashShieldedSwapAddress("shielded"))
        assertTrue(public.publicDeposit)
        assertFalse(shielded.publicDeposit)
        assertEquals(
            co.electriccoin.zcash.ui.design.util.imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded),
            public.from.smallIcon
        )
        assertEquals(
            co.electriccoin.zcash.ui.design.util.imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded),
            shielded.from.smallIcon
        )
    }

    @Test
    fun localFundingFollowsThePaymentPoolForMixedAddresses() = kotlinx.coroutines.runBlocking {
        val destination = WalletAddress.Unified.new("unified")
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val quote = FakeSwapQuote(
                destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
                originAsset = SwapAssetTestFixture.zecAsset(),
                mode = mode,
                depositAddress = ZcashShieldedSwapAddress(destination.address)
            )
            for (public in listOf(true, false)) {
                val payment = if (public) ValuePool.Transparent else ValuePool.Orchard
                val change = if (public) ValuePool.Orchard else ValuePool.Transparent
                val sdk = poolProposal(change, payment, change)
                every { sdk.totalFeeRequired() } returns Zatoshi(10_000)
                val draft = if (mode == SwapMode.EXACT_INPUT) {
                    ExactInputSwapTransactionProposal(destination, Zatoshi(100), Memo(""), sdk, quote)
                } else {
                    ExactOutputSwapTransactionProposal(destination, Zatoshi(100), Memo(""), sdk, quote)
                }
                val state = SwapQuoteInternalState(draft, quote, zashi())
                repeat(2) {
                    val rendered = mapper.createState(state, {}, {}, {})
                    assertEquals(public, rendered.publicDeposit)
                    val icon = if (public) {
                        co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded
                    } else {
                        co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded
                    }
                    assertEquals(co.electriccoin.zcash.ui.design.util.imageRes(icon), rendered.from.smallIcon)
                }
                verify(exactly = 1) { sdk.toByteArray() }
            }
        }
    }

    @Test
    fun freshQuoteShowsSignedDifferenceAndStaleQuoteDoesNot() {
        val now = kotlin.time.Clock.System.now()
        val quote = FakeSwapQuote(
            destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
            originAsset = SwapAssetTestFixture.zecAsset(),
            mode = SwapMode.EXACT_INPUT,
            amountInUsd = BigDecimal("10"),
            amountOutUsd = BigDecimal("9.85"),
            timestamp = now,
            deadline = now + kotlin.time.Duration.parse("5m"),
        )
        fun map(q: FakeSwapQuote) = mapper.createState(
            SwapQuoteInternalState(null, q, zashi()), {}, {}, {}
        )
        assertEquals(
            co.electriccoin.zcash.ui.design.component.QuoteValueDifferenceState(
                percentage = co.electriccoin.zcash.ui.design.util.stringRes("-1.50%"),
                explanation = co.electriccoin.zcash.ui.design.util.stringRes(R.string.private_value_difference_known),
                isNegative = true,
                validUntilMillis = (now + kotlin.time.Duration.parse("3m")).toEpochMilliseconds(),
            ),
            map(quote).to.valueDifference,
        )
        kotlin.test.assertNull(map(quote.copy(timestamp = now - kotlin.time.Duration.parse("4m"))).to.valueDifference)
        val missingOutput = map(quote.copy(amountOutUsd = BigDecimal.ZERO))
        kotlin.test.assertNull(missingOutput.to.valueDifference)
        assertEquals(
            co.electriccoin.zcash.ui.design.util.stringRes(R.string.private_quote_estimate_unavailable),
            missingOutput.to.fiatAmount,
        )
        val missingInput = map(quote.copy(amountInUsd = BigDecimal.ZERO))
        kotlin.test.assertNull(missingInput.to.valueDifference)
        assertEquals(
            co.electriccoin.zcash.ui.design.util.stringRes(R.string.private_quote_estimate_unavailable),
            missingInput.from.fiatAmount,
        )
        assertEquals(
            co.electriccoin.zcash.ui.design.util.stringRes(R.string.private_quote_estimate_unavailable).withStyle(),
            missingInput.amount.subtitle,
        )
    }

    @Test
    fun expiredSwapAndPaymentReviewReturnWithoutFunding() {
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val quote = FakeSwapQuote(
                destinationAsset = destinationAsset,
                mode = mode,
                deadline = kotlin.time.Clock.System.now() + kotlin.time.Duration.parse("5m 30s"),
            )
            var returns = 0
            val state = mapper.createState(
                SwapQuoteInternalState(null, quote, zashi()),
                onBack = { returns++ },
                onSubmitQuoteClick = { error("Expired quote must not submit") },
                onNavigateToOnRampSwap = { error("Expired quote must not open funding") },
            )
            assertEquals(co.electriccoin.zcash.ui.design.R.string.general_back, state.primaryButton.text.resourceId())
            assertEquals(R.string.private_wallet_quote_expired, state.infoText?.resourceId())
            state.primaryButton.onClick()
            assertEquals(1, returns)
        }
    }

    @Test
    fun confirmRenderedBeforeExpiryDoesNotLeaveTheReview() {
        val quote = FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        var expired = false
        val state = mapper.createState(
            SwapQuoteInternalState(null, quote, zashi()),
            onBack = { error("Confirm must not navigate back") },
            onSubmitQuoteClick = { error("The quote expired before the click") },
            onNavigateToOnRampSwap = { error("The quote expired before funding") },
            expired = { expired },
        )
        expired = true
        state.primaryButton.onClick()
    }

    @Test
    fun exactOutputDisplaysActualIncludedAllowance() {
        val quote = FakeSwapQuote(
            destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
            originAsset = SwapAssetTestFixture.zecAsset(),
            mode = SwapMode.EXACT_OUTPUT,
            amountInFormatted = BigDecimal("0.00906756"),
            amountInUsd = BigDecimal("11.54073699"),
            amountOutUsd = BigDecimal("9.99997785"),
            inputAllowance = BigDecimal("0.00004534"),
            slippage = BigDecimal("0.5"),
        )
        val state = mapper.createState(SwapQuoteInternalState(null, quote, zashi()), {}, {}, {})
        val allowance = state.items.last()
        assertEquals(R.string.private_included_input_allowance, allowance.description.resourceId())
        assertEquals(
            co.electriccoin.zcash.ui.design.util.stringRes(cash.z.ecc.android.sdk.model.Zatoshi(4534)).withStyle(),
            allowance.title,
        )
        assertEquals(co.electriccoin.zcash.ui.design.util.stringResByDynamicCurrencyNumber(
            BigDecimal("0.0577064850"),
            cash.z.ecc.android.sdk.model.FiatCurrency.USD.symbol,
        ).withStyle(), allowance.subtitle)
        assertEquals(quote.amountInFormatted, SwapQuoteInternalState(null, quote, zashi()).total)
        val zeroAllowance = mapper.createState(
            SwapQuoteInternalState(null, quote.copy(inputAllowance = BigDecimal.ZERO), zashi()), {}, {}, {}
        ).items.last()
        val zeroFiat = (zeroAllowance.subtitle as StyledStringResource.ByStringResource).resource
        assertEquals("$0.00", zeroFiat.getString(RuntimeEnvironment.getApplication(), Locale.US))
    }

    @get:Rule
    val composeTestRule = createComposeRule()

    private val defaultUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val sdkAccount = Account.new(defaultUuid)
    private val mapper = SwapQuoteVMMapper()
    private val destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "usdc", chainTicker = "eth")

    @Test
    fun theFromRowNamesTheSelectedZashiAccount() {
        val fromRow = createItems(account = zashi(), destinationAsset = destinationAsset).first()

        assertEquals(R.string.accounts_zashi, fromRow.title.resourceId())
    }

    @Test
    fun theFromRowNamesTheSelectedKeystoneAccount() {
        val fromRow = createItems(account = keystone(), destinationAsset = destinationAsset).first()

        assertEquals(R.string.accounts_keystone, fromRow.title.resourceId())
    }

    @Test
    fun theFromRowNamesTheSelectedLedgerAccount() {
        val fromRow = createItems(account = ledger(), destinationAsset = destinationAsset).first()

        assertEquals(R.string.accounts_ledger, fromRow.title.resourceId())
    }

    @Test
    fun theFromRowIsAbsentWhenTheDestinationAssetIsZec() {
        val items = createItems(account = zashi(), destinationAsset = SwapAssetTestFixture.zecAsset())

        assertEquals(
            emptyList(),
            items.filter { it.description.resourceId() == R.string.swapAndPay_swapFrom }
        )
    }

    @Test
    fun incomingQuoteDoesNotInventAWalletTransactionFee() {
        val items = createItems(zashi(), SwapAssetTestFixture.zecAsset())
        assertFalse(items.any { it.description.resourceId() == R.string.private_wallet_transaction_fee })
    }

    @Test
    fun tokenAmountsAndMinimumKeepExactAtomicPrecision() {
        val quote = FakeSwapQuote(
            destinationAsset = SwapAssetTestFixture.zecAsset(),
            mode = SwapMode.FLEX_INPUT,
            amountInFormatted = BigDecimal("0.00012345"),
            amountOutFormatted = BigDecimal("0.12345678"),
            minimumAmountIn = BigDecimal("0.00012300"),
            minimumAmountOut = BigDecimal("0.12283949"),
        )
        val state = mapper.createState(
            SwapQuoteInternalState(null, quote, zashi()),
            onBack = {},
            onSubmitQuoteClick = {},
            onNavigateToOnRampSwap = {}
        )
        val context: Application = RuntimeEnvironment.getApplication()
        val cutoff = checkNotNull(state.minimumDeposit).subtitle as StyledStringResource.ByStringResource
        assertTrue(cutoff.resource.getString(context, Locale.US).contains(" UTC"))
        assertEquals("0.00012345", state.from.amount.getString(context, Locale.US))
        assertEquals("0.12345678", state.to.amount.getString(context, Locale.US))
        assertEquals(
            "Minimum received: 0.12283949 zec",
            checkNotNull(state.infoText).getString(context, Locale.US)
        )
        val total = (state.amount.title as StyledStringResource.ByStringResource).resource
        assertEquals("0.00012345 btc", total.getString(context, Locale.US))
    }

    @Test
    fun incomingQuoteFeeNoteRendersWithoutFormatConversionFailure() {
        assertQuoteRowsRender(SwapMode.FLEX_INPUT, SwapAssetTestFixture.zecAsset())
    }

    @Test
    fun outgoingExactInputFeeNoteRendersWithoutFormatConversionFailure() {
        assertQuoteRowsRender(SwapMode.EXACT_INPUT, destinationAsset)
    }

    @Test
    fun outgoingExactOutputFeeNoteRendersWithoutFormatConversionFailure() {
        assertQuoteRowsRender(SwapMode.EXACT_OUTPUT, destinationAsset)
    }

    @Test
    @Config(qualifiers = "es-w411dp-h891dp")
    fun spanishPaymentShowsFeeAndWarnsBeforeProceedingBelowMarket() {
        val context: Application = RuntimeEnvironment.getApplication()
        val quote = FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_OUTPUT)
        val state = mapper.createState(
            SwapQuoteInternalState(null, quote, zashi()), {}, {}, {},
            priceCheck = IndependentPriceCheck.Compared(BigDecimal("-15"), Long.MAX_VALUE),
            expired = { false },
        )
        val notice = requireNotNull(state.priceCheck)
        assertTrue(notice.isWarning)
        assertEquals("15.0 % por debajo del precio de mercado", notice.label.getString(context))
        assertEquals("Pagar de todos modos", state.primaryButton.text.getString(context))
        assertQuoteRowsRender(SwapMode.EXACT_OUTPUT, destinationAsset, 320, 1.3f, spanish = true)
    }

    @Test
    fun depositDeadlineDistinguishesBothOccurrencesOfTheSameLocalTime() {
        val context: Application = RuntimeEnvironment.getApplication()
        val paris = java.time.ZoneId.of("Europe/Paris")
        val first = java.time.ZonedDateTime.of(2026, 10, 25, 2, 30, 42, 0, paris)
        val before = StringResource.ByDeadline(first).getString(context, Locale.US)
        val after = StringResource.ByDeadline(first.plusHours(1)).getString(context, Locale.US)
        assertTrue(before.contains("2:30:42") && before.endsWith(" UTC+02:00"), before)
        assertTrue(after.contains("2:30:42") && after.endsWith(" UTC+01:00"), after)
    }

    @Test
    @Config(qualifiers = "es-w411dp-h891dp")
    fun incomingQuoteCostsFitNarrowScreenWithLargeText() {
        assertQuoteRowsRender(SwapMode.FLEX_INPUT, SwapAssetTestFixture.zecAsset(), 320, 1.6f, spanish = true)
    }

    @Test
    fun outgoingExactInputCostsFitNarrowScreenWithLargeText() {
        assertQuoteRowsRender(SwapMode.EXACT_INPUT, destinationAsset, 320, 1.6f)
    }

    @Test
    fun outgoingExactOutputCostsFitNarrowScreenWithLargeText() {
        assertQuoteRowsRender(SwapMode.EXACT_OUTPUT, destinationAsset, 320, 1.6f)
    }

    private fun assertQuoteRowsRender(
        mode: SwapMode,
        asset: SwapAsset,
        width: Int = 360,
        fontScale: Float = 1f,
        spanish: Boolean = false,
    ) {
        val items = createItems(zashi(), asset, mode)
        var view: View? = null
        composeTestRule.setContent {
            view = LocalView.current
            val density = LocalDensity.current.density
            CompositionLocalProvider(LocalDensity provides Density(density, fontScale)) {
                ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                    Column(
                        Modifier.width(width.dp)
                            .verticalScroll(rememberScrollState())
                            .background(ZashiColors.Surfaces.bgPrimary)
                            .padding(24.dp)
                    ) {
                        Column(Modifier.testTag("quote-rows")) {
                            items.forEach { item -> SwapQuoteInfo(item) }
                        }
                    }
                }
            }
        }
        composeTestRule.waitForIdle()
        val label = composeTestRule.onNodeWithText(if (spanish) "Comisión de NEAR" else "NEAR platform fee")
        val included = composeTestRule.onNodeWithText(
            if (spanish) "0.25 % incluido en la cotización" else "0.25% included in quote"
        )
        val labelBounds = label.fetchSemanticsNode().boundsInRoot
        val titleBounds = included.fetchSemanticsNode().boundsInRoot
        val rowBounds = composeTestRule.onNodeWithTag("quote-rows").fetchSemanticsNode().boundsInRoot
        assertTrue(labelBounds.width >= rowBounds.width * .95f, "Provider label lost its available width")
        assertTrue(labelBounds.height < labelBounds.width * .3f, "Provider label became a vertical character column")
        assertTrue(titleBounds.top >= labelBounds.bottom, "Explanation must be below the label")
        assertTrue(titleBounds.bottom - labelBounds.top < rowBounds.width * .7f, "Provider block is excessively tall")
        val target = composeTestRule.onNodeWithText(recipient)
        val refundRow = composeTestRule.onNodeWithText(refund)
        composeTestRule.onNodeWithText("deposit-address").assertDoesNotExist()
        val nodes = if (mode == SwapMode.FLEX_INPUT) {
            target.assertDoesNotExist()
            val heading = composeTestRule.onNodeWithText(
                if (spanish) "Solo para reembolsos" else "Refund address only",
                substring = true
            )
            val deadline = composeTestRule.onNodeWithText(" UTC", substring = true)
            listOf(label, included, heading, refundRow, deadline)
        } else {
            refundRow.assertDoesNotExist()
            listOf(label, included, target)
        }
        for (node in nodes) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action -> action(layouts) }
            assertFalse(layouts.single().hasVisualOverflow, "Quote text is clipped or ellipsized")
        }
        saveLayoutScreenshot(checkNotNull(view), mode, width, fontScale)
    }

    private fun saveLayoutScreenshot(view: View, mode: SwapMode, width: Int, fontScale: Float) {
        val output = System.getenv("QUOTE_LAYOUT_SCREENSHOTS") ?: return
        val bounds = composeTestRule.onNodeWithTag("quote-rows").fetchSemanticsNode().boundsInRoot
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        composeTestRule.runOnUiThread { view.draw(Canvas(bitmap)) }
        val crop =
            Bitmap.createBitmap(
                bitmap,
                bounds.left.toInt(),
                bounds.top.toInt(),
                bounds.width.toInt(),
                bounds.height.toInt()
            )
        val target = File(output, "${mode.name.lowercase()}-$width-$fontScale.png")
        checkNotNull(target.parentFile).mkdirs()
        target.outputStream().use { crop.compress(Bitmap.CompressFormat.PNG, 100, it) }
        crop.recycle()
        bitmap.recycle()
    }

    private val refund = "bc1" + "ab".repeat(28) + "end"
    private val recipient = "0x" + "ab".repeat(18) + "1234"

    private fun createItems(
        account: WalletAccount,
        destinationAsset: SwapAsset,
        mode: SwapMode = SwapMode.EXACT_INPUT
    ): List<SwapQuoteInfoItem> {
        val state =
            mapper.createState(
                state =
                    SwapQuoteInternalState(
                        proposal = null,
                        quote = FakeSwapQuote(
                            destinationAsset = destinationAsset,
                            mode = mode,
                            destinationAddress = co.electriccoin.zcash.ui.common.model.DynamicSwapAddress(recipient),
                            refundAddress = co.electriccoin.zcash.ui.common.model.DynamicSwapAddress(refund),
                            minimumAmountIn = if (mode == SwapMode.FLEX_INPUT) BigDecimal("1.49") else null,
                        ),
                        account = account
                    ),
                onBack = {},
                onSubmitQuoteClick = {},
                onNavigateToOnRampSwap = {}
            )
        return listOfNotNull(state.minimumDeposit) + state.items
    }

    private fun zashi(isSelected: Boolean = true) =
        ZodlAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            saplingAddress = "s",
            orchardBalance = null,
            saplingBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun keystone(isSelected: Boolean = true) =
        KeystoneAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
        )

    private fun ledger(isSelected: Boolean = true) =
        LedgerAccount(
            sdkAccount = sdkAccount,
            unifiedAddress = "u",
            transparentAddress = "t",
            orchardBalance = null,
            ironwoodBalance = null,
            transparentBalance = null,
            isSelected = isSelected,
            deviceIdentity = "tpk0-deadbeef",
            zip32AccountIndex = Zip32AccountIndex.new(0L),
        )

    private fun StringResource.resourceId(): Int = (this as StringResource.ByResource).resource

    private fun StyledStringResource.resourceId(): Int =
        (this as StyledStringResource.ByStringResource).resource.resourceId()
}
