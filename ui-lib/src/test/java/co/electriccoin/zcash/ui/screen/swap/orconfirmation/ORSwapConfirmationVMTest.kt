package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import co.electriccoin.zcash.ui.common.repository.IncomingOwner
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.SavedStateHandle
import co.electriccoin.zcash.di.viewModelModule
import org.koin.core.parameter.parametersOf
import org.koin.dsl.koinApplication
import org.koin.dsl.module
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveORSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import java.math.BigDecimal
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.time.Instant

/**
 * The swap deposit confirmation screen: sharing the deposit QR hands the share use case the deposit address
 * together with the composed "send X TOKEN on CHAIN" text, and the copy actions put the address and the amount
 * on the clipboard. The fiat symbol comes from `android.icu`, which the JVM android stubs cannot answer, so
 * [FiatCurrency.USD] is stubbed for the state to build.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ORSwapConfirmationVMTest {
    private lateinit var dispatcher: TestDispatcher

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
        mockkObject(FiatCurrency.USD)
        every { FiatCurrency.USD.symbol } returns "$"
    }

    @AfterTest
    fun tearDown() {
        unmockkObject(FiatCurrency.USD)
        Dispatchers.resetMain()
    }

    @Test
    fun shareSendsTheDepositQrWithTheComposedShareText() =
        runTest(dispatcher) {
            val shareQR = mockk<ShareQRUseCase>(relaxed = true)
            val vm = startedVm(shareQR = shareQR)

            val funding = requireNotNull(vm.state.value).withFundingPermission("deposit") { true }
            assertEquals(DEPOSIT_ADDRESS, funding.qr)
            funding.shareButton.onClick()
            runCurrent()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = DEPOSIT_ADDRESS,
                    shareText =
                        stringRes(
                            R.string.swap_to_zec_share_text,
                            AMOUNT_IN.toPlainString(),
                            "BTC",
                            stringRes("BTC"),
                            CURRENCY_TICKER,
                            "0.49999",
                            "2100-01-01 00:00:00"
                        ),
                    sharePickerText = stringRes(R.string.swap_deposit_chooser_title),
                    filenamePrefix = "swap_deposit_address_",
                    centerIcon = null,
                    isAllowed = any(),
                )
            }
        }

    @Test
    fun stagedSharingDoesNotAuthorizeAReplacementWithTheSameAddress() = runTest(dispatcher) {
        val quotes = MutableStateFlow<SwapQuoteData?>(null)
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val vm = startedVm(shareQR = share, quotes = quotes)
        val visit = ScreenVisit()
        requireNotNull(vm.state.value).withFundingPermission("deposit", visit::isCurrent).shareButton.onClick()
        runCurrent()
        val permit = slot<() -> Boolean>()
        coVerify(exactly = 1) { share(any(), any(), any(), any(), any(), capture(permit)) }
        assertEquals(true, permit.captured())

        val original = quotes.value
        quotes.value = SwapQuoteData.Success(fundingQuote(AMOUNT_IN))
        assertFalse(permit.captured())
        quotes.value = original
        visit.end()
        assertFalse(permit.captured())
    }

    @Test
    fun copyActionsPutTheAddressAndTheAmountOnTheClipboard() =
        runTest(dispatcher) {
            val copyToClipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
            val vm = startedVm(copyToClipboard = copyToClipboard)
            val state = requireNotNull(vm.state.value)

            requireNotNull(state.minimumDeposit?.subtitle)
            state.copyButton.onClick()
            state.onAmountClick()

            verify(exactly = 1) { copyToClipboard(DEPOSIT_ADDRESS) }
            verify(exactly = 1) { copyToClipboard(AMOUNT_IN.toPlainString()) }
        }

    @Test
    fun staleButtonsCannotCopyAfterSameAddressReplacementOrReturn() = runTest(dispatcher) {
        val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
        val quotes = MutableStateFlow<SwapQuoteData?>(null)
        val vm = startedVm(copyToClipboard = clipboard, quotes = quotes)
        val visit = ScreenVisit()
        val displayed = requireNotNull(vm.state.value).withFundingPermission("deposit", visit::isCurrent)

        val newAmount = BigDecimal("0.6")
        quotes.value = SwapQuoteData.Success(fundingQuote(newAmount))
        displayed.copyButton.onClick()
        displayed.onAmountClick()
        verify(exactly = 0) { clipboard(any<String>()) }

        runCurrent()
        assertEquals(null, vm.state.value)
        visit.end()
        displayed.copyButton.onClick()
        verify(exactly = 0) { clipboard(DEPOSIT_ADDRESS) }
    }

    @Test
    fun clearingLoadingAndReplacementRetireFundingAndSentActions() = runTest(dispatcher) {
        val replacements = listOf(
            null,
            SwapQuoteData.Loading,
            SwapQuoteData.Error(SwapMode.FLEX_INPUT, IllegalStateException("unavailable")),
            SwapQuoteData.Success(fundingQuote(BigDecimal("0.7"))),
        )
        for (next in replacements) {
            val quotes = MutableStateFlow<SwapQuoteData?>(null)
            val save = mockk<SaveORSwapUseCase>(relaxed = true)
            val vm = startedVm(saveORSwap = save, quotes = quotes)
            val shown = requireNotNull(vm.state.value)
            quotes.value = next
            shown.primaryButton.onClick()
            shown.onBack()
            runCurrent()
            assertEquals(null, vm.state.value)
            assertEquals(null, vm.dialogState.value)
            verify(exactly = 0) { save(any()) }
            coVerify(exactly = 1) { save.persistBeforeFunding(any()) }
        }
    }

    @Test
    fun registeredConfirmationUsesTheNavigationHandle() = runTest(dispatcher) {
        val expected = SwapQuoteData.Success(fundingQuote(AMOUNT_IN), IncomingOwner(mockk()) { true })
        val quotes = MutableStateFlow<SwapQuoteData?>(expected)
        val dependencies = module {
            single<SwapRepository> { mockk { every { quote } returns quotes } }
            single<CancelSwapQuoteUseCase> { mockk() }
            single<CopyToClipboardUseCase> { mockk() }
            single<NavigationRouter> { FakeNavigationRouter() }
            single<SaveORSwapUseCase> { mockk() }
            single<ShareQRUseCase> { mockk() }
        }
        val graph = koinApplication { modules(viewModelModule, dependencies) }
        try {
            val handle = SavedStateHandle(mapOf("publicationId" to expected.publicationId))
            val vm = graph.koin.get<ORSwapConfirmationVM> { parametersOf(handle) }
            assertEquals(true, vm.owns(expected))
        } finally {
            graph.close()
        }
    }

    @Test
    fun legacyRouteCannotAdoptANewPublication() = runTest(dispatcher) {
        val save = mockk<SaveORSwapUseCase>(relaxed = true)
        val vm = startedVm(saveORSwap = save, legacy = true)
        assertEquals(null, vm.state.value)
        coVerify(exactly = 0) { save.persistBeforeFunding(any()) }
    }

    @Test
    fun trackingIsSavedBeforeFundingInstructionsAppear() = runTest(dispatcher) {
        val save = mockk<SaveORSwapUseCase>(relaxed = true)
        val vm = startedVm(saveORSwap = save)
        requireNotNull(vm.state.value)
        coVerify(exactly = 1) { save.persistBeforeFunding(any()) }
    }

    @Test
    fun trackingRecoveryRetiresOnlyTheFailureDialogAndItsActions() = runTest(dispatcher) {
        val save = mockk<SaveORSwapUseCase>()
        val cancel = mockk<CancelSwapQuoteUseCase>(relaxed = true)
        io.mockk.coEvery { save.persistBeforeFunding(any()) } throws IllegalStateException() andThen Unit
        var observer: kotlinx.coroutines.Job? = null
        val vm = startedVm(saveORSwap = save, cancel = cancel, onCollect = { observer = it })
        val error = requireNotNull(vm.dialogState.value)
        assertEquals(null, vm.state.value)

        fun restart() {
            requireNotNull(observer).cancel()
            testScheduler.advanceTimeBy(cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds)
            runCurrent()
            observer = backgroundScope.launch { vm.state.collect {} }
            runCurrent()
        }

        restart()
        assertEquals(null, vm.dialogState.value)
        requireNotNull(vm.state.value).onBack()
        val confirmation = requireNotNull(vm.dialogState.value)
        restart()
        error.onBack()
        error.positive.onClick()
        error.negative.onClick()
        verify(exactly = 0) { cancel.cancelIncoming(any()) }
        assertEquals(confirmation, vm.dialogState.value)
    }

    @Test
    fun retiringTheFundingScreenDropsItsQrUntilTrackingIsReadyAgain() = runTest(dispatcher) {
        var observer: kotlinx.coroutines.Job? = null
        val vm = startedVm(onCollect = { observer = it })
        val old = requireNotNull(vm.state.value)
        assertEquals(true, vm.canDisplay(old))
        requireNotNull(observer).cancel()
        testScheduler.advanceTimeBy(cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds)
        runCurrent()
        assertEquals(null, vm.state.value)
        assertFalse(vm.canDisplay(old))
        backgroundScope.launch { vm.state.collect {} }
        runCurrent()
        assertFalse(vm.canDisplay(old))
        assertEquals(true, vm.canDisplay(requireNotNull(vm.state.value)))
    }

    @Test
    fun expiredFundingKeepsTrackingActionAndBlocksDepositSharing() = runTest(dispatcher) {
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val vm = startedVm(copyToClipboard = copy, shareQR = share, deadline = Instant.parse("2000-01-01T00:00:00Z"))
        val state = requireNotNull(vm.state.value).withFundingPermission("deposit") { true }
        assertFalse(state.fundingEnabled)
        assertEquals(null, state.minimumDeposit)
        assertEquals(
            stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
            requireNotNull(state.expiredBackButton).text,
        )
        requireNotNull(state.expiryMessage)
        state.copyButton.onClick()
        state.shareButton.onClick()
        state.onAmountClick()
        runCurrent()
        verify(exactly = 0) { copy(any<String>()) }
        coVerify(exactly = 0) { share(any(), any(), any(), any(), any(), any()) }
    }

    private fun TestScope.startedVm(
        copyToClipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        shareQR: ShareQRUseCase = mockk(relaxed = true),
        router: FakeNavigationRouter = FakeNavigationRouter(),
        saveORSwap: SaveORSwapUseCase = mockk(relaxed = true),
        deadline: Instant = Instant.parse("2100-01-01T00:00:00Z"),
        quotes: MutableStateFlow<SwapQuoteData?> = MutableStateFlow(null),
        legacy: Boolean = false,
        cancel: CancelSwapQuoteUseCase = mockk(relaxed = true),
        onCollect: (kotlinx.coroutines.Job) -> Unit = {},
    ): ORSwapConfirmationVM {
        quotes.value = SwapQuoteData.Success(fundingQuote(AMOUNT_IN, deadline), IncomingOwner(mockk()) { true })
        val swapRepository = mockk<SwapRepository> { every { quote } returns quotes }
        val vm =
            ORSwapConfirmationVM(
                swapRepository = swapRepository,
                savedState = SavedStateHandle(
                    if (legacy) emptyMap() else mapOf(
                        "publicationId" to (quotes.value as SwapQuoteData.Success).publicationId
                    )
                ),
                cancelSwapQuote = cancel,
                copyToClipboard = copyToClipboard,
                navigationRouter = router,
                saveORSwap = saveORSwap,
                shareQR = shareQR,
            )
        onCollect(backgroundScope.launch { vm.state.collect { } })
        runCurrent()
        return vm
    }

    private fun fundingQuote(amount: BigDecimal, deadline: Instant = Instant.parse("2100-01-01T00:00:00Z")) =
        FakeSwapQuote(
            originAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
            destinationAsset = SwapAssetTestFixture.zecAsset(),
            mode = SwapMode.FLEX_INPUT,
            amountIn = amount,
            amountInFormatted = amount,
            minimumAmountIn = amount - BigDecimal("0.00001"),
            amountOutFormatted = BigDecimal.ONE,
            depositAddress = DEPOSIT_ADDRESS,
            destinationAddress = "u1destination",
            refundAddress = "bc1refund",
            deadline = deadline,
        )
}

private const val DEPOSIT_ADDRESS = "bc1syntheticdepositaddresswithaspecificending"

private val AMOUNT_IN = BigDecimal("0.5")

private class FakeNavigationRouter : NavigationRouter {
    var backCount = 0
        private set
    val forwardedRoutes = mutableListOf<Any>()
    val replacedRoutes = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) {
        replacedRoutes.addAll(routes)
    }

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() {
        backCount++
    }

    override fun backTo(route: KClass<*>) = Unit

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
