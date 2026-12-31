package co.electriccoin.zcash.ui.screen.pay

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.GetCuratedSwapAssetsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetPreselectedSwapAssetUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectABSwapRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSlippageUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapAssetPickerUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapQuoteIfAvailableUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapRefundWarningUseCase
import co.electriccoin.zcash.ui.common.usecase.RequestSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.ScanResult
import co.electriccoin.zcash.ui.design.component.AssetCardState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldInnerState
import co.electriccoin.zcash.ui.design.component.NumberTextFieldState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.styledStringResource
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import io.mockk.withInstanceFactory
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
abstract class PayVMFixture {
    protected val mainDispatcher = UnconfinedTestDispatcher()

    protected companion object {
        const val BTC_ADDRESS = "1BpEi6DfDAUFd7GtittLSdBeYJvcoaVggu"
        const val ETH_ADDRESS = "0xde709f2102306220921060314715629080e2fb77"
    }

    protected fun contactOnChain(chainTicker: String): EnhancedABContact =
        mockk(relaxed = true) {
            every { blockchain } returns SwapAssetTestFixture.blockchain(chainTicker)
            every { address } returns if (chainTicker == "btc") BTC_ADDRESS else ETH_ADDRESS
        }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }
}

class PayVMQuoteOwnershipTest : PayVMFixture() {
    @Test
    fun lastEditWhileTheFirstAssetLoadsWinsOverTheRequestAmount() = runTest {
        val edited = NumberTextFieldInnerState.fromAmount(BigDecimal.ONE)
        val converted = NumberTextFieldInnerState.fromAmount(BigDecimal("0.00001"))
        for (fiat in listOf(true, false)) {
            val pending = CompletableDeferred<SwapAsset>()
            val harness = harness(
                pendingDefault = pending,
                amountRecompute = converted,
                fiatRecompute = NumberTextFieldInnerState.fromAmount(BigDecimal("100000")),
            )
            harness.collectState(this)
            harness.onAddressChange("bitcoin:$BTC_ADDRESS?amount=2")
            val before = harness.editAmount
            val previous = harness.capturedState
            pending.complete(SwapAssetTestFixture.asset())
            assertEquals(BigDecimal("2"), harness.capturedState.amount.amount)
            before(previous.amount, previous.fiatAmount, fiat)
            assertEquals(BigDecimal("2"), harness.capturedState.amount.amount)
            if (fiat) {
                before(previous.amount, edited, true)
                assertEquals(edited, harness.capturedState.fiatAmount)
                assertEquals(converted, harness.capturedState.amount)
            } else {
                before(edited, previous.fiatAmount, false)
                assertEquals(edited, harness.capturedState.amount)
                assertEquals(BigDecimal("100000"), harness.capturedState.fiatAmount.amount)
            }
        }
    }

    @Test
    fun tokenEditDeliveredDuringRefundWarningRequiresANewQuoteTap() = runTest {
        val warning = CompletableDeferred<Boolean>()
        val harness = harness()
        harness.collectState(this)
        harness.onAddressChange(BTC_ADDRESS)
        val one = NumberTextFieldInnerState.fromAmount(BigDecimal.ONE)
        val two = NumberTextFieldInnerState.fromAmount(BigDecimal("2"))
        harness.onTextFieldChange(one, NumberTextFieldInnerState())
        val edit = harness.editAmount
        coEvery { harness.navigateToSwapRefundWarning(any(), any()) } coAnswers { warning.await() }
        harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, BTC_ADDRESS)
        coVerify(exactly = 1) { harness.navigateToSwapRefundWarning(any(), any()) }
        edit(two, NumberTextFieldInnerState(), false)
        warning.complete(true)

        assertEquals(two.amount, harness.capturedState.amount.amount)
        val message = stringRes(co.electriccoin.zcash.ui.R.string.private_quote_changed)
        assertEquals(message, harness.vm.state.value?.infoFooter)
        coVerify(exactly = 0) {
            harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
        }
        harness.onRequestSwapQuoteClick(BigDecimal("2"), null, BTC_ADDRESS)
        coVerify(exactly = 1) {
            harness.requestSwapQuote.requestExactOutput(BigDecimal("2"), BTC_ADDRESS, any(), any(), any(), null)
        }
    }

    @Test
    fun repricedFiatRequiresReviewAgainIfTheWarningWasOpen() = runTest {
        val warning = CompletableDeferred<Boolean>()
        val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal("100"))
        val token = NumberTextFieldInnerState.fromAmount(BigDecimal("0.001"))
        val revised = NumberTextFieldInnerState.fromAmount(BigDecimal("0.002"))
        val harness = harness(amountRecompute = revised)
        harness.collectState(this)
        harness.onAddressChange(BTC_ADDRESS)
        harness.editAmount(token, fiat, true)
        coEvery { harness.navigateToSwapRefundWarning(any(), any()) } coAnswers { warning.await() }
        harness.onRequestSwapQuoteClick(assertNotNull(token.amount), fiat.amount, BTC_ADDRESS)
        coVerify(exactly = 1) { harness.navigateToSwapRefundWarning(any(), any()) }
        val live = SwapAssetTestFixture.asset(usdPrice = BigDecimal("50000"))
        harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(listOf(live))
        warning.complete(true)
        val message = stringRes(co.electriccoin.zcash.ui.R.string.private_quote_changed)
        assertEquals(message, harness.vm.state.value?.infoFooter)
        coVerify(exactly = 0) {
            harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
        }
        harness.onAddressChange("")
        assertNull(harness.vm.state.value?.infoFooter)
        harness.onAddressChange(BTC_ADDRESS)
        harness.onRequestSwapQuoteClick(assertNotNull(revised.amount), fiat.amount, BTC_ADDRESS)
        coVerify(exactly = 1) {
            harness.requestSwapQuote.requestExactOutput(BigDecimal("0.002"), BTC_ADDRESS, live, any(), any(), null)
        }
        assertNull(harness.vm.state.value?.infoFooter)
    }

    @Test
    fun zecPriceChangeInvalidatesThePreviousCrossPayEstimate() = runTest {
        val harness = harness()
        harness.collectState(this)
        harness.onAddressChange(BTC_ADDRESS)
        val old = harness.onRequestSwapQuoteClick
        val zec = SwapAssetTestFixture.asset("zec", "zec", BigDecimal("15"))
        harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(zecAsset = zec)
        old(BigDecimal.ONE, null, BTC_ADDRESS)
        coVerify(exactly = 0) { harness.navigateToSwapRefundWarning(any(), any()) }
        harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, BTC_ADDRESS)
        coVerify(exactly = 1) { harness.navigateToSwapRefundWarning(any(), any()) }
    }

    @Test
    fun fiatInputKeepsItsValueWhenTheTokenPriceChanges() = runTest {
        val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal("100"))
        val token = NumberTextFieldInnerState.fromAmount(BigDecimal("0.001"))
        val converted = NumberTextFieldInnerState.fromAmount(BigDecimal("0.002"))
        val harness = harness(amountRecompute = converted)
        harness.collectState(this)
        harness.editAmount(token, fiat, true)
        val before = harness.editAmount
        before(token, fiat, false)
        val live = SwapAssetTestFixture.asset(usdPrice = BigDecimal("50000"))
        harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(listOf(live))
        before(token, fiat, false)
        assertEquals(fiat, harness.capturedState.fiatAmount)
        assertEquals(converted, harness.capturedState.amount)
    }

    @Test
    fun previousAccountCannotStartCrossPay() = runTest {
        val harness = harness()
        harness.collectState(this)
        harness.onAddressChange(BTC_ADDRESS)
        val old = harness.onRequestSwapQuoteClick
        harness.selectedAccount.value = mockk<ZodlAccount>(relaxed = true)
        old(BigDecimal.ONE, null, BTC_ADDRESS)
        coVerify(exactly = 0) { harness.navigateToSwapRefundWarning(any(), any()) }
        harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, BTC_ADDRESS)
        coVerify(exactly = 1) { harness.navigateToSwapRefundWarning(any(), any()) }
    }

    @Test
    fun renderedQuoteCallbackRejectsAmountEditUntilCurrentCallbackIsUsed() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            harness.onAddressChange(BTC_ADDRESS)
            harness.onTextFieldChange(
                NumberTextFieldInnerState.fromAmount(BigDecimal.ONE), NumberTextFieldInnerState()
            )
            val staleCallback = harness.onRequestSwapQuoteClick

            harness.onTextFieldChange(
                NumberTextFieldInnerState.fromAmount(BigDecimal("2")), NumberTextFieldInnerState()
            )
            staleCallback(BigDecimal.ONE, null, BTC_ADDRESS)
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }

            harness.onRequestSwapQuoteClick(BigDecimal("2"), null, BTC_ADDRESS)
            coVerify(exactly = 1) {
                harness.requestSwapQuote.requestExactOutput(BigDecimal("2"), BTC_ADDRESS, any(), any(), any(), null)
            }
        }

    @Test
    fun renderedQuoteCallbackRejectsTokenEditUntilCurrentCallbackIsUsed() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
            val wbtc = SwapAssetTestFixture.asset(tokenTicker = "wbtc", chainTicker = "eth")
            val harness = harness(
                preselect = eth,
                assetResult = wbtc,
                assets = SwapAssetTestFixture.assetsData(data = listOf(eth, wbtc))
            )
            harness.collectState(this)
            harness.onAddressChange(ETH_ADDRESS)
            val staleCallback = harness.onRequestSwapQuoteClick

            harness.onSwapAssetPickerClick()
            staleCallback(BigDecimal.ONE, null, ETH_ADDRESS)
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }

            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, ETH_ADDRESS)
            coVerify(exactly = 1) {
                harness.requestSwapQuote.requestExactOutput(BigDecimal.ONE, ETH_ADDRESS, wbtc, any(), any(), null)
            }
        }
}

/**
 * [PayVM] owns the selected asset + slippage. Selecting an asset atomically recomputes the fiat
 * amount in a single state update (no observer feedback loop), the slippage picker round-trips, the
 * exact-output quote is pinned to the asset + slippage at click time, and the cancel-confirmation
 * flow (back while requesting, then confirm/dismiss) drives the cancel sheet.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PayVMTest : PayVMFixture() {
    @Test
    fun catalogRefreshCannotSilentlyChangeTokenPrecision() = runTest {
        val selected = SwapAssetTestFixture.asset()
        val harness = harness(preselect = selected, assets = SwapAssetTestFixture.assetsData(data = listOf(selected)))
        harness.collectState(this)
        assertEquals(selected, harness.capturedState.asset)

        harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(
            data = listOf(SwapAssetTestFixture.asset(decimals = 6))
        )

        assertNull(harness.capturedState.asset)
    }

    @Test
    fun contactChoiceWinsOverAnUnrelatedDefaultLoadedWhilePicking() = runTest {
        val pending = CompletableDeferred<SwapAsset>()
        val btc = SwapAssetTestFixture.asset()
        val eth = SwapAssetTestFixture.asset("eth", "eth", usdPrice = BigDecimal("2000"))
        val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal("100"))
        val harness = harness(
            pendingDefault = pending,
            amountRecompute = NumberTextFieldInnerState.fromAmount(BigDecimal("0.001")),
            assets = SwapAssetTestFixture.assetsData(data = listOf(btc, eth))
        )
        harness.collectState(this)
        harness.onTextFieldChange(NumberTextFieldInnerState(), fiat)
        val contact = CompletableDeferred<EnhancedABContact>()
        coEvery { harness.navigateToSelectSwapRecipient(null) } coAnswers { contact.await() }
        harness.onAddressBookClick()
        pending.complete(btc)
        assertNull(harness.capturedState.asset)

        contact.complete(contactOnChain("eth"))

        assertNull(harness.capturedState.asset)
        assertEquals(fiat, harness.capturedState.fiatAmount)
        assertNull(harness.capturedState.amount.amount)
    }

    @Test
    fun cancellingAnOpenTokenPickerReleasesTheWaitingDefault() = runTest {
        val pending = CompletableDeferred<SwapAsset>()
        val btc = SwapAssetTestFixture.asset()
        val harness = harness(
            pendingDefault = pending,
            assets = SwapAssetTestFixture.assetsData(data = listOf(btc))
        )
        harness.collectState(this)
        val answer = CompletableDeferred<SwapAsset?>()
        coEvery { harness.navigateToSwapAssetPicker(any()) } coAnswers { answer.await() }
        harness.onSwapAssetPickerClick()
        pending.complete(btc)
        assertNull(harness.capturedState.asset)

        answer.complete(null)

        assertEquals(btc, harness.capturedState.asset)
    }

    @Test
    fun removedManualChoiceStaysEmptyWhenTheInitialDefaultReturns() = runTest {
        val pending = CompletableDeferred<SwapAsset>()
        val initial = SwapAssetTestFixture.asset()
        val manual = SwapAssetTestFixture.asset("eth", "eth")
        val harness = harness(
            pendingDefault = pending,
            assetResult = manual,
            assets = SwapAssetTestFixture.assetsData(data = listOf(manual)),
        )
        harness.collectState(this)
        harness.onSwapAssetPickerClick()
        assertEquals(manual, harness.capturedState.asset)

        harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(data = listOf(initial))
        assertNull(harness.capturedState.asset)
        pending.complete(initial)
        assertNull(harness.capturedState.asset)
    }

    @Test
    fun assetPickerResultPreservesFiatAndRecomputesAmountExactlyOnce() =
        runTest {
            val asset = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth")
            val typedFiat = NumberTextFieldInnerState.fromAmount(BigDecimal("123"))
            val recomputedAmount = NumberTextFieldInnerState.fromAmount(BigDecimal("0.5"))
            val harness = harness(
                assetResult = asset,
                assets = SwapAssetTestFixture.assetsData(data = listOf(asset)),
                amountRecompute = recomputedAmount,
            )
            harness.collectState(this)
            harness.onTextFieldChange(NumberTextFieldInnerState(), typedFiat)

            harness.onSwapAssetPickerClick()

            assertEquals("eth", harness.capturedState.asset?.tokenTicker)
            assertEquals(typedFiat, harness.capturedState.fiatAmount)
            assertEquals(recomputedAmount, harness.capturedState.amount)
            // Recompute happens once for the single asset change — proves there is no feedback loop.
            verify(exactly = 1) { harness.mapper.createAmountInnerState(typedFiat, any(), asset) }
        }

    @Test
    fun reselectingCachedAssetKeepsFiatUntilLivePriceRecomputesTokenAmount() =
        runTest {
            val cachedAsset = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", usdPrice = null)
            val liveAsset =
                SwapAssetTestFixture.asset(
                    tokenTicker = "eth",
                    chainTicker = "eth",
                    usdPrice = BigDecimal("2")
                )
            val typedFiat = NumberTextFieldInnerState.fromAmount(BigDecimal("50"))
            val recomputedAmount = NumberTextFieldInnerState.fromAmount(BigDecimal("25"))
            val cachedAssets = SwapAssetsData(data = listOf(cachedAsset), isLoading = true)
            val harness =
                harness(
                    assetResult = cachedAsset,
                    preselect = cachedAsset,
                    assets = cachedAssets,
                    amountRecompute = recomputedAmount
                )
            harness.collectState(this)
            harness.onTextFieldChange(NumberTextFieldInnerState(), typedFiat)

            harness.onSwapAssetPickerClick()
            assertEquals(typedFiat, harness.capturedState.fiatAmount)
            assertNull(harness.capturedState.amount.amount)
            verify(exactly = 0) { harness.mapper.createAmountInnerState(any(), any(), cachedAsset) }

            harness.repositoryAssets.value = SwapAssetsData(data = listOf(liveAsset), isLoading = false)

            // A cached picker result delivered after live prices must not replace the refreshed draft.
            harness.onSwapAssetPickerClick()
            assertEquals(typedFiat, harness.capturedState.fiatAmount)
            assertEquals(recomputedAmount, harness.capturedState.amount)
            assertEquals(liveAsset, harness.capturedState.asset)
            verify(exactly = 1) {
                harness.mapper.createAmountInnerState(typedFiat, any(), liveAsset)
            }
        }

    @Test
    fun periodicPriceUpdatePreservesTypedTokens() = checkPriceUpdate(fromPicker = false)

    @Test
    fun pickerReturningDuringPriceUpdatePreservesTypedTokens() = checkPriceUpdate(fromPicker = true)

    private fun checkPriceUpdate(fromPicker: Boolean) =
        runTest {
            val selectedAsset =
                SwapAssetTestFixture.asset(
                    tokenTicker = "eth",
                    chainTicker = "eth",
                    usdPrice = BigDecimal("2")
                )
            val refreshedAsset =
                SwapAssetTestFixture.asset(
                    tokenTicker = "eth",
                    chainTicker = "eth",
                    usdPrice = BigDecimal("3")
                )
            val typedAmount = NumberTextFieldInnerState.fromAmount(BigDecimal("25"))
            val typedFiat = NumberTextFieldInnerState.fromAmount(BigDecimal("50"))
            val harness =
                harness(
                    preselect = selectedAsset,
                    assets = SwapAssetsData(data = listOf(selectedAsset)),
                    fiatRecompute = NumberTextFieldInnerState.fromAmount(BigDecimal("75")),
                )
            harness.collectState(this)
            harness.onTextFieldChange(typedAmount, typedFiat)

            val live = SwapAssetsData(data = listOf(refreshedAsset), isLoading = false)
            coEvery { harness.navigateToSwapAssetPicker(any()) } coAnswers {
                // The new price is visible synchronously before the queued collector runs.
                harness.repositoryAssets.value = live
                selectedAsset
            }
            if (fromPicker) harness.onSwapAssetPickerClick() else harness.repositoryAssets.value = live
            verify(exactly = 1) { harness.mapper.createFiatAmountInnerState(any(), any(), refreshedAsset) }

            assertEquals(typedAmount, harness.capturedState.amount)
            assertEquals(BigDecimal("75"), harness.capturedState.fiatAmount.amount)
            assertEquals(refreshedAsset, harness.capturedState.asset)
        }

    @Test
    fun slippagePickerResultAppliedToState() =
        runTest {
            val harness = harness(slippageResult = BigDecimal("7"))
            harness.collectState(this)

            harness.onSlippageClick(null)

            assertEquals(BigDecimal("7"), harness.capturedState.slippage)
            coVerify { harness.navigateToSlippage(BigDecimal("2"), null, SwapMode.EXACT_OUTPUT) }
        }

    @Test
    fun requestQuotePinsSelectedAssetAndSlippage() =
        runTest {
            val asset = SwapAssetTestFixture.asset(tokenTicker = "btc")
            val harness = harness(preselect = asset)
            harness.collectState(this)

            harness.onAddressChange(BTC_ADDRESS)

            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)

            coVerify(exactly = 1) {
                harness.requestSwapQuote.requestExactOutput(
                    amount = BigDecimal("1"),
                    address = BTC_ADDRESS,
                    selectedAsset = asset,
                    slippage = BigDecimal("2"),
                    canNavigateToSwapQuote = any(),
                    contactNetwork = null
                )
            }
        }

    // region quote-request guards

    @Test
    fun requestQuoteIgnoredWhenNoAssetSelected() =
        runTest {
            val harness = harness(preselect = null)
            harness.collectState(this)

            harness.onAddressChange(BTC_ADDRESS)

            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)

            assertNull(harness.capturedState.asset)
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun requestingQuoteTogglesRequestingFlag() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            val gate = harness.makeQuoteHang()

            harness.onAddressChange(BTC_ADDRESS)

            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)
            assertEquals(true, harness.capturedState.isRequestingQuote)

            gate.complete(Unit)
            assertEquals(false, harness.capturedState.isRequestingQuote)
        }

    @Test
    fun refundWarningCancelledSkipsQuoteAndClearsRequestingFlag() =
        runTest {
            val harness = harness(refundWarningResult = false)
            harness.collectState(this)

            harness.onAddressChange(BTC_ADDRESS)

            harness.onRequestSwapQuoteClick(BigDecimal("1"), BigDecimal("100"), BTC_ADDRESS)

            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }
            assertEquals(false, harness.capturedState.isRequestingQuote)
        }

    @Test
    fun refundWarningReceivesFiatAmountInExactOutputMode() =
        runTest {
            val harness = harness()
            harness.collectState(this)

            harness.onAddressChange(BTC_ADDRESS)

            harness.onRequestSwapQuoteClick(BigDecimal("1"), BigDecimal("100"), BTC_ADDRESS)

            coVerify(exactly = 1) {
                harness.navigateToSwapRefundWarning(fiatAmount = BigDecimal("100"), mode = SwapMode.EXACT_OUTPUT)
            }
        }

    // endregion

    // region cancel / back flow

    @Test
    fun backCancelsSwapWhenNoQuotePending() =
        runTest {
            val harness = harness()
            harness.collectState(this)

            harness.onBack()

            assertNull(harness.vm.cancelState.value)
            coVerify(exactly = 1) { harness.cancelSwap() }
        }

    @Test
    fun backWhileRequestingShowsCancelConfirmation() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            harness.makeQuoteHang()
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)

            harness.onBack()

            assertNotNull(harness.vm.cancelState.value)
        }

    @Test
    fun backFromCancelConfirmationChecksForAvailableQuote() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            val gate = harness.makeQuoteHang()
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)
            harness.onBack() // requesting -> show cancel confirmation
            gate.complete(Unit) // request finishes -> no longer requesting, sheet still visible

            harness.onBack() // now resolves the cancel confirmation

            assertNull(harness.vm.cancelState.value)
            coVerify { harness.navigateToSwapQuoteIfAvailable(any()) }
        }

    @Test
    fun cancelConfirmationNegativeButtonCancelsSwap() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            harness.makeQuoteHang()
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)
            harness.onBack()

            harness.vm.cancelState.value
                ?.negativeButton
                ?.onClick
                ?.invoke()
            mainDispatcher.scheduler.advanceUntilIdle() // let the 350ms dismiss delay elapse

            assertNull(harness.vm.cancelState.value)
            coVerify(exactly = 1) { harness.cancelSwap() }
        }

    @Test
    fun cancelConfirmationPositiveButtonChecksForQuote() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            harness.makeQuoteHang()
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal("1"), null, BTC_ADDRESS)
            harness.onBack()

            harness.vm.cancelState.value
                ?.positiveButton
                ?.onClick
                ?.invoke()

            assertNull(harness.vm.cancelState.value)
            coVerify { harness.navigateToSwapQuoteIfAvailable(any()) }
        }

    // endregion

    // region input editing

    @Test
    fun scanResultPreservesCompatiblePaymentRequestAndClearsContact() =
        runTest {
            val harness =
                harness(
                    recipient = contactOnChain("btc"),
                    scanResult = ScanResult(
                        address = BTC_ADDRESS,
                        amount = BigDecimal("2.5"),
                        rawInput = "bitcoin:$BTC_ADDRESS?amount=2.5"
                    )
                )
            harness.collectState(this)
            harness.onAddressBookClick() // select a contact first, to prove the scan clears it

            harness.onQrCodeScannerClick()

            assertEquals("bitcoin:$BTC_ADDRESS?amount=2.5", harness.capturedState.address)
            assertEquals(0, BigDecimal("2.5").compareTo(harness.capturedState.amount.amount))
            assertNull(harness.capturedState.selectedABContact)
            verify(exactly = 0) { harness.navigationRouter.back() }
        }

    @Test
    fun addressBookSelectionSetsContactAndClearsAddress() =
        runTest {
            val pending = CompletableDeferred<SwapAsset>()
            val harness = harness(recipient = contactOnChain("btc"), pendingDefault = pending)
            harness.collectState(this)

            harness.onAddressChange("typed-before-picking")
            harness.onAddressBookClick()
            pending.complete(SwapAssetTestFixture.asset())
            assertNull(harness.capturedState.asset)

            assertNotNull(harness.capturedState.selectedABContact)
            assertEquals("", harness.capturedState.address)
        }

    @Test
    fun addressChangeClearsSelectedContact() =
        runTest {
            val harness = harness(recipient = contactOnChain("btc"))
            harness.collectState(this)
            harness.onAddressBookClick()
            assertNotNull(harness.capturedState.selectedABContact)

            harness.onAddressChange("zs1-typed-address")

            assertEquals("zs1-typed-address", harness.capturedState.address)
            assertNull(harness.capturedState.selectedABContact)
        }

    @Test
    fun assetPickerRemainsEditableAfterSelectingContact() =
        runTest {
            val harness = harness(recipient = contactOnChain("eth"))
            harness.collectState(this)
            harness.onAddressBookClick()

            harness.onSwapAssetPickerClick()

            coVerify { harness.navigateToSwapAssetPicker() }
            coVerify { harness.navigateToSelectSwapRecipient(network = "btc") }
        }

    // endregion

    @Test
    fun tokenNetworkChangeRetainsContactAndCorrectionQuotesWithoutLeavingForm() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth")
            val btc = SwapAssetTestFixture.asset()
            val contact = contactOnChain("eth")
            val harness = harness(
                preselect = eth,
                recipient = contact,
                assets = SwapAssetTestFixture.assetsData(data = listOf(btc, eth)),
            )
            coEvery { harness.navigateToSwapAssetPicker(any()) } returnsMany listOf(btc, eth)
            harness.collectState(this)
            harness.onAddressBookClick()

            harness.onSwapAssetPickerClick()
            assertEquals(contact, harness.capturedState.selectedABContact)
            assertEquals(btc, harness.capturedState.asset)
            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, ETH_ADDRESS)
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }

            harness.onSwapAssetPickerClick()
            assertEquals(contact, harness.capturedState.selectedABContact)
            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, ETH_ADDRESS)
            coVerify(exactly = 1) {
                harness.requestSwapQuote.requestExactOutput(BigDecimal.ONE, ETH_ADDRESS, eth, BigDecimal("2"),
                    any(), "eth")
            }
        }

    @Test
    fun callbackWithStaleAddressDoesNotRequestQuote() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, "stale-address")
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun cancelledQuoteClearsLoadingAndAllowsCorrectedRetryInSameForm() =
        runTest {
            val harness = harness()
            var attempts = 0
            coEvery {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            } coAnswers {
                attempts++
                if (attempts == 1) throw CancellationException("Controlled test cancellation")
            }
            harness.collectState(this)
            harness.onAddressChange(BTC_ADDRESS)
            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, BTC_ADDRESS)
            assertEquals(false, harness.capturedState.isRequestingQuote)

            val corrected = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
            harness.onAddressChange(corrected)
            harness.onRequestSwapQuoteClick(BigDecimal.ONE, null, corrected)
            assertEquals(2, attempts)
            assertEquals(false, harness.capturedState.isRequestingQuote)
            coVerify(exactly = 1) {
                harness.requestSwapQuote.requestExactOutput(any(), corrected, any(), any(), any(), null)
            }
        }


}

@Suppress("LongMethod")
class PayVMInvoiceTest : PayVMFixture() {
    @Test
    fun userAmountEditAfterBitcoinRequestSurvivesNetworkCorrection() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
            val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc", decimals = 8)
            val harness = harness(preselect = eth, assetResult = btc)
            harness.collectState(this)
            val request = "bitcoin:$BTC_ADDRESS?amount=0.5"
            harness.onAddressChange(request)
            val edited = NumberTextFieldInnerState.fromAmount(BigDecimal("0.75"))
            harness.onTextFieldChange(edited, NumberTextFieldInnerState())

            harness.onSwapAssetPickerClick()

            assertEquals(btc, harness.capturedState.asset)
            assertEquals(request, harness.capturedState.address)
            assertEquals(edited, harness.capturedState.amount)
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun delayedCursorMovementCannotRestoreAnEarlierInvoiceAmount() = runTest {
        for (editingFiat in listOf(false, true)) {
            val harness = harness(fiatRecompute = NumberTextFieldInnerState.fromAmount(BigDecimal("500")))
            harness.collectState(this)
            harness.onAddressChange("bitcoin:$BTC_ADDRESS?amount=0.5")
            val shown = harness.capturedState
            val stale = harness.editAmount
            val updated = NumberTextFieldInnerState.fromAmount(BigDecimal("0.75"))
            val fiat = NumberTextFieldInnerState.fromAmount(BigDecimal("750"))
            harness.editAmount(updated, fiat, editingFiat)
            stale(shown.amount, shown.fiatAmount, editingFiat)
            harness.onAddressChange(BTC_ADDRESS)
            assertEquals(updated, harness.capturedState.amount)
            assertEquals(fiat, harness.capturedState.fiatAmount)
        }
    }

    @Test
    fun replacingAnInvoiceClearsItsAmountAndIgnoresOldFieldEvents() = runTest {
        val harness = harness(
            recipient = contactOnChain("btc"),
            scanResult = ScanResult(address = BTC_ADDRESS, amount = null),
            fiatRecompute = NumberTextFieldInnerState.fromAmount(BigDecimal("500")),
        )
        harness.collectState(this)
        val request = "bitcoin:$BTC_ADDRESS?amount=0.5"
        harness.onAddressChange(request)
        val previous = harness.capturedState
        val oldEdit = harness.editAmount
        assertEquals(BigDecimal("0.5"), previous.amount.amount)
        assertNotNull(previous.fiatAmount.amount)
        harness.onQrCodeScannerClick()
        oldEdit(previous.amount, previous.fiatAmount, false)
        assertEquals(BTC_ADDRESS, harness.capturedState.address)
        assertNull(harness.capturedState.amount.amount)
        assertNull(harness.capturedState.fiatAmount.amount)

        harness.onAddressChange(request)
        harness.onAddressBookClick()
        assertNotNull(harness.capturedState.selectedABContact)
        assertNull(harness.capturedState.amount.amount)
        assertNull(harness.capturedState.fiatAmount.amount)
    }

    @Test
    fun changingNetworksNeverReusesAnInvoiceQuantityInAnotherCurrency() = runTest {
        val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
        val harness = harness(
            assetResult = eth,
            assets = SwapAssetTestFixture.assetsData(data = listOf(SwapAssetTestFixture.asset(), eth)),
        )
        harness.collectState(this)
        harness.onAddressChange("bitcoin:$BTC_ADDRESS?amount=0.5")
        assertNotNull(harness.capturedState.amount.amount)
        harness.onSwapAssetPickerClick()
        assertEquals(eth, harness.capturedState.asset)
        assertNull(harness.capturedState.amount.amount)
        harness.onAddressChange(ETH_ADDRESS)
        assertNull(harness.capturedState.amount.amount)
    }

    @Test
    fun replacingARequestPreservesAnExplicitAmountEdit() = runTest {
        val harness = harness()
        harness.collectState(this)
        harness.onAddressChange("bitcoin:$BTC_ADDRESS?amount=0.5")
        val edited = NumberTextFieldInnerState.fromAmount(BigDecimal("0.75"))
        harness.onTextFieldChange(edited, NumberTextFieldInnerState())
        harness.onAddressChange(BTC_ADDRESS)
        assertEquals(edited, harness.capturedState.amount)
    }

    @Test
    fun repeatedBitcoinRequestTextPreservesUserAmountAndNewRequestPrefills() =
        runTest {
            val harness = harness()
            harness.collectState(this)
            val request = "bitcoin:$BTC_ADDRESS?amount=0.5"
            harness.onAddressChange(request)
            val edited = NumberTextFieldInnerState.fromAmount(BigDecimal("0.75"))
            harness.onTextFieldChange(edited, NumberTextFieldInnerState())

            harness.onAddressChange(request)
            assertEquals(edited, harness.capturedState.amount)

            harness.onAddressChange("bitcoin:$BTC_ADDRESS?amount=0.25")
            assertEquals(0, BigDecimal("0.25").compareTo(harness.capturedState.amount.amount))
            coVerify(exactly = 0) {
                harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
            }
        }

    @Test
    fun paymentUriAmountAppliesWhenAssetIsCorrected() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
            val harness = harness(
                assetResult = eth,
                assets = SwapAssetTestFixture.assetsData(data = listOf(SwapAssetTestFixture.asset(), eth)),
            )
            harness.collectState(this)
            harness.onTextFieldChange(
                NumberTextFieldInnerState.fromAmount(BigDecimal("0.5")),
                NumberTextFieldInnerState()
            )
            harness.onAddressChange("ethereum:$ETH_ADDRESS@1?value=1e18")
            assertEquals(BigDecimal("0.5"), harness.capturedState.amount.amount)

            val amount = harness.capturedState.amount
            val end = co.electriccoin.zcash.ui.design.component.TextSelection.End
            harness.onTextFieldChange(
                amount.copy(innerTextFieldState = amount.innerTextFieldState.copy(selection = end)),
                harness.capturedState.fiatAmount,
            )
            harness.onSwapAssetPickerClick()

            assertEquals(eth, harness.capturedState.asset)
            assertEquals(0, BigDecimal.ONE.compareTo(harness.capturedState.amount.amount))
            assertEquals("ethereum:$ETH_ADDRESS@1?value=1e18", harness.capturedState.address)
        }

    @Test
    fun subAtomicPaymentCannotRequestAnExactOutputQuote() = runTest {
        val harness = harness()
        harness.collectState(this)
        harness.onAddressChange(BTC_ADDRESS)
        val amount = BigDecimal("0.000000009")
        harness.onTextFieldChange(NumberTextFieldInnerState.fromAmount(amount), NumberTextFieldInnerState())
        harness.onRequestSwapQuoteClick(amount, null, BTC_ADDRESS)
        coVerify(exactly = 0) {
            harness.requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun priceRefreshDoesNotOverwriteEditedPaymentAmount() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
            val harness = harness(preselect = eth, assets = SwapAssetTestFixture.assetsData(data = listOf(eth)))
            harness.collectState(this)
            harness.onAddressChange("ethereum:$ETH_ADDRESS@1?value=1e18")
            val editedAmount = NumberTextFieldInnerState.fromAmount(BigDecimal("2"))
            harness.onTextFieldChange(editedAmount, NumberTextFieldInnerState())
            val refreshedEth = SwapAssetTestFixture.asset(
                tokenTicker = "eth",
                chainTicker = "eth",
                decimals = 18,
                usdPrice = BigDecimal("2000")
            )

            harness.repositoryAssets.value = SwapAssetTestFixture.assetsData(data = listOf(refreshedEth))

            assertEquals(refreshedEth, harness.capturedState.asset)
            assertEquals(editedAmount, harness.capturedState.amount)
            assertEquals("ethereum:$ETH_ADDRESS@1?value=1e18", harness.capturedState.address)
        }

    @Test
    fun paymentUriAmountAppliesWhenFirstCompatibleAssetIsSelected() =
        runTest {
            val eth = SwapAssetTestFixture.asset(tokenTicker = "eth", chainTicker = "eth", decimals = 18)
            val harness = harness(
                preselect = null,
                assetResult = eth,
                assets = SwapAssetTestFixture.assetsData(data = listOf(eth)),
            )
            harness.collectState(this)
            harness.onAddressChange("ethereum:$ETH_ADDRESS@1?value=1e18")
            assertNull(harness.capturedState.asset)

            harness.onSwapAssetPickerClick()

            assertEquals(eth, harness.capturedState.asset)
            assertEquals(0, BigDecimal.ONE.compareTo(harness.capturedState.amount.amount))
        }
}

private fun harness(
    pendingDefault: CompletableDeferred<SwapAsset>? = null,
    preselect: SwapAsset? = SwapAssetTestFixture.asset(),
    slippageResult: BigDecimal? = null,
    assetResult: SwapAsset? = null,
    fiatRecompute: NumberTextFieldInnerState = NumberTextFieldInnerState(),
    amountRecompute: NumberTextFieldInnerState = NumberTextFieldInnerState(),
    recipient: EnhancedABContact? = null,
    scanResult: ScanResult? = null,
    assets: SwapAssetsData = SwapAssetTestFixture.assetsData(),
    refundWarningResult: Boolean = true
): Harness {
    val navigateToSlippage =
        mockk<NavigateToSlippageUseCase> {
            coEvery { this@mockk.invoke(any(), any(), any()) } returns slippageResult
        }
    val navigateToSwapAssetPicker =
        mockk<NavigateToSwapAssetPickerUseCase> {
            coEvery { this@mockk.invoke(any()) } returns assetResult
        }
    val navigateToSelectSwapRecipient =
        mockk<NavigateToSelectABSwapRecipientUseCase> { coEvery { this@mockk.invoke(any()) } returns recipient }
    val navigateToScanAddress =
        mockk<NavigateToScanGenericAddressUseCase> { coEvery { this@mockk.invoke() } returns scanResult }
    val preselectSwapAsset =
        mockk<GetPreselectedSwapAssetUseCase> {
            if (pendingDefault != null) {
                coEvery { this@mockk.invoke() } coAnswers { pendingDefault.await() }
            } else if (preselect != null) {
                coEvery { this@mockk.invoke() } returns preselect
            } else {
                // Never resolves -> the VM keeps `asset` null (covers the no-asset-selected path).
                coEvery { this@mockk.invoke() } coAnswers { awaitCancellation() }
            }
        }
    val navigateToSwapRefundWarning =
        mockk<NavigateToSwapRefundWarningUseCase> {
            coEvery { this@mockk.invoke(any(), any()) } returns refundWarningResult
        }
    val requestSwapQuote = mockk<RequestSwapQuoteUseCase>(relaxed = true)
    val cancelSwap = mockk<CancelSwapUseCase>(relaxed = true)
    val navigateToSwapQuoteIfAvailable = mockk<NavigateToSwapQuoteIfAvailableUseCase>(relaxed = true)
    val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    val repositoryAssets = MutableStateFlow(assets)
    val getSwapAssets =
        mockk<GetCuratedSwapAssetsUseCase> { every { observe() } returns repositoryAssets }
    val selectedAccount = MutableStateFlow<WalletAccount?>(mockk<ZodlAccount>(relaxed = true))
    coEvery { requestSwapQuote.captureWarningOwner() } coAnswers {
        selectedAccount.value?.let { PaymentDraftOwner(it, null) { true } }
    }
    val getSelectedWalletAccount =
        mockk<GetSelectedWalletAccountUseCase> {
            every { observe() } returns selectedAccount
            every { currentOrNull() } answers { selectedAccount.value }
        }
    val mapper =
        mockk<ExactOutputVMMapper> {
            every { createFiatAmountInnerState(any(), any(), any()) } returns fiatRecompute
            every { createAmountInnerState(any(), any(), any()) } returns amountRecompute
        }
    val swapRepository =
        mockk<SwapRepository>(relaxed = true) {
            every { this@mockk.assets } returns repositoryAssets
        }

    val harness =
        Harness(
            navigateToSelectSwapRecipient = navigateToSelectSwapRecipient,
            navigateToSlippage = navigateToSlippage,
            navigateToSwapAssetPicker = navigateToSwapAssetPicker,
            navigateToSwapRefundWarning = navigateToSwapRefundWarning,
            requestSwapQuote = requestSwapQuote,
            mapper = mapper,
            cancelSwap = cancelSwap,
            navigateToSwapQuoteIfAvailable = navigateToSwapQuoteIfAvailable,
            navigationRouter = navigationRouter,
            selectedAccount = selectedAccount,
            repositoryAssets = repositoryAssets
        )

    // The VM exposes its callbacks only through ExactOutputVMMapper.createState; capture the
    // callbacks object and pull each handler out by name, so adding/reordering a callback can't
    // silently misroute the others.
    val renderedState = PayState(
        info = IconButtonState(0) {},
        address = TextFieldState(stringRes("")) {},
        addressPlaceholder = stringRes(""),
        asset = AssetCardState.Data(
            token = stringRes(""), bigIcon = null, smallIcon = null, isEnabled = true, onClick = {}
        ),
        abButton = IconButtonState(0) {},
        qrButton = IconButtonState(0) {},
        amount = NumberTextFieldState {},
        amountFiat = NumberTextFieldState {},
        zecAmount = styledStringResource(""),
        slippage = ButtonState(stringRes("")),
        infoFooter = null,
        errorFooter = null,
        primaryButton = null,
        onBack = {}
    )
    // Avoid instrumenting immutable UI values while MockK records the mapper return type.
    withInstanceFactory({ renderedState }) {
        every { mapper.createState(any(), any()) } answers {
            val callbacks = arg<ExactOutputStateCallbacks>(1)
            harness.capturedState = firstArg()
            harness.onBack = callbacks.onBack
            harness.onSwapAssetPickerClick = callbacks.onSwapAssetPickerClick
            harness.onSlippageClick = callbacks.onSlippageClick
            harness.onRequestSwapQuoteClick = callbacks.onRequestSwapQuoteClick
            harness.onAddressChange = callbacks.onAddressChange
            harness.editAmount = callbacks.onTextFieldChange
            harness.onQrCodeScannerClick = callbacks.onQrCodeScannerClick
            harness.onAddressBookClick = callbacks.onAddressBookClick
            renderedState
        }
    }

    harness.vm =
        PayVM(
            getCuratedSwapAssetsUseCase = getSwapAssets,
            getSelectedWalletAccount = getSelectedWalletAccount,
            swapRepository = swapRepository,
            cancelSwap = cancelSwap,
            navigationRouter = navigationRouter,
            requestSwapQuote = requestSwapQuote,
            navigateToSwapQuoteIfAvailable = navigateToSwapQuoteIfAvailable,
            exactOutputVMMapper = mapper,
            navigateToScanAddress = navigateToScanAddress,
            navigateToSelectSwapRecipient = navigateToSelectSwapRecipient,
            getPreselectedSwapAsset = preselectSwapAsset,
            navigateToSlippage = navigateToSlippage,
            navigateToSwapAssetPicker = navigateToSwapAssetPicker,
            navigateToSwapRefundWarning = navigateToSwapRefundWarning,
        )
    return harness
}

@OptIn(ExperimentalCoroutinesApi::class)

private class Harness(
    val navigateToSelectSwapRecipient: NavigateToSelectABSwapRecipientUseCase,
    val navigateToSlippage: NavigateToSlippageUseCase,
    val navigateToSwapAssetPicker: NavigateToSwapAssetPickerUseCase,
    val navigateToSwapRefundWarning: NavigateToSwapRefundWarningUseCase,
    val requestSwapQuote: RequestSwapQuoteUseCase,
    val mapper: ExactOutputVMMapper,
    val cancelSwap: CancelSwapUseCase,
    val navigateToSwapQuoteIfAvailable: NavigateToSwapQuoteIfAvailableUseCase,
    val navigationRouter: NavigationRouter,
    val selectedAccount: MutableStateFlow<WalletAccount?>,
    val repositoryAssets: MutableStateFlow<SwapAssetsData>,
) {
    lateinit var vm: PayVM
    lateinit var capturedState: InternalState
    var onBack: () -> Unit = {}
    var onSlippageClick: (BigDecimal?) -> Unit = {}
    var onSwapAssetPickerClick: () -> Unit = {}
    var onAddressBookClick: () -> Unit = {}
    var onAddressChange: (String) -> Unit = {}
    lateinit var editAmount: PayAmountChange
    fun onTextFieldChange(amount: NumberTextFieldInnerState, fiat: NumberTextFieldInnerState) =
        editAmount(amount, fiat, amount.amount == null && fiat.amount != null)
    var onQrCodeScannerClick: () -> Unit = {}
    var onRequestSwapQuoteClick: (BigDecimal, BigDecimal?, String) -> Unit = { _, _, _ -> }

    /** Makes the next exact-output quote request hang so `isRequestingQuote` stays true. */
    fun makeQuoteHang(): CompletableDeferred<Unit> {
        val gate = CompletableDeferred<Unit>()
        coEvery {
            requestSwapQuote.requestExactOutput(any(), any(), any(), any(), any(), any())
        } coAnswers { gate.await() }
        return gate
    }

    fun collectState(scope: TestScope) {
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { vm.state.collect {} }
        scope.backgroundScope.launch(UnconfinedTestDispatcher(scope.testScheduler)) { vm.cancelState.collect {} }
    }
}
