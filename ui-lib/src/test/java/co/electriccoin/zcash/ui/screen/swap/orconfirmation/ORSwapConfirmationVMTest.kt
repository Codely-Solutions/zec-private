package co.electriccoin.zcash.ui.screen.swap.orconfirmation

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.FiatCurrency
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.near.SwapOutputProvenanceFixture
import co.electriccoin.zcash.ui.common.model.near.SwapType
import co.electriccoin.zcash.ui.common.model.near.reviewedIdentity
import co.electriccoin.zcash.ui.common.repository.IncomingSwapOwner
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import kotlinx.coroutines.test.advanceTimeBy
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.SaveORSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareImageUseCase
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.util.FileShareUtil
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicReference
import java.io.File
import java.io.OutputStream
import java.math.BigDecimal
import kotlin.reflect.KClass
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.time.Duration.Companion.milliseconds

/**
 * The swap deposit confirmation screen: sharing the deposit QR hands the share use case the deposit address
 * together with the composed "send X TOKEN on CHAIN" text, and the copy actions put the address and the amount
 * on the clipboard. The fiat symbol comes from `android.icu`, which the JVM android stubs cannot answer, so
 * [FiatCurrency.USD] is stubbed for the state to build.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ORSwapConfirmationVMTest {
    @get:Rule val directory = TemporaryFolder()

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

            requireNotNull(vm.state.value).shareButton.onClick()
            runCurrent()

            coVerify(exactly = 1) {
                shareQR(
                    qrData = DEPOSIT_ADDRESS,
                    shareText =
                        stringRes(
                            R.string.swap_to_zec_share_text,
                            stringResByNumber(AMOUNT_IN),
                            "BTC",
                            stringRes("BTC"),
                            CURRENCY_TICKER
                        ),
                    sharePickerText = stringRes("Swap Deposit Address"),
                    filenamePrefix = "swap_deposit_address_",
                    centerIcon = null,
                    isAllowed = any()
                )
            }
        }

    @Test
    fun copyActionsPutTheAddressAndTheAmountOnTheClipboard() =
        runTest(dispatcher) {
            val copyToClipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
            val vm = startedVm(copyToClipboard = copyToClipboard)
            val state = requireNotNull(vm.state.value)

            state.copyButton.onClick()
            state.onAmountClick()

            verify(exactly = 1) { copyToClipboard(DEPOSIT_ADDRESS) }
            verify(exactly = 1) { copyToClipboard(AMOUNT_IN.toPlainString()) }
        }

    @Test
    fun depositCopyRequiresTheCurrentForegroundScreenAndRenderedGrant() = runTest(dispatcher) {
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val access = AppAccessSession().apply { unlock() }
        val entry = ActiveNavigationEntry("deposit", "Deposit")
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter> { every { activeEntry } returns active }
        val vm = startedVm(copyToClipboard = copy, router = router, access = access, sourceEntryId = entry.id)
        val original = requireNotNull(vm.state.value)

        active.value = entry.copy(hostResumed = false)
        original.onAmountClick()
        original.copyButton.onClick()
        active.value = ActiveNavigationEntry("other", "Deposit help")
        original.onAmountClick()
        original.copyButton.onClick()
        active.value = entry
        access.lock()
        access.unlock()
        original.onAmountClick()
        original.copyButton.onClick()
        verify(exactly = 0) { copy(any<String>()) }

        runCurrent()
        val unlocked = requireNotNull(vm.state.value)
        unlocked.onAmountClick()
        unlocked.copyButton.onClick()
        verify(exactly = 1) { copy(AMOUNT_IN.toPlainString()) }
        verify(exactly = 1) { copy(DEPOSIT_ADDRESS) }
    }

    @Test
    fun depositCopyAndShareStayWithTheVisitThatDisplayedThem() = runTest(dispatcher) {
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val entry = ActiveNavigationEntry("deposit", "Deposit")
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter> { every { activeEntry } returns active }
        val vm = startedVm(copyToClipboard = copy, shareQR = share, router = router, sourceEntryId = entry.id)
        val original = requireNotNull(vm.state.value)

        active.value = ActiveNavigationEntry("help", "Deposit help")
        runCurrent()
        active.value = entry.copy(routeActivation = 2, foregroundActivation = 2)
        runCurrent()
        original.copyButton.onClick()
        original.onAmountClick()
        original.shareButton.onClick()
        runCurrent()

        verify(exactly = 0) { copy(any<String>()) }
        coVerify(exactly = 0) { share(DEPOSIT_ADDRESS, any(), any(), "swap_deposit_address_", null, any()) }

        val rendered = requireNotNull(vm.state.value)
        rendered.copyButton.onClick()
        rendered.onAmountClick()
        rendered.shareButton.onClick()
        runCurrent()

        verify(exactly = 1) { copy(DEPOSIT_ADDRESS) }
        verify(exactly = 1) { copy(AMOUNT_IN.toPlainString()) }
        coVerify(exactly = 1) { share(DEPOSIT_ADDRESS, any(), any(), "swap_deposit_address_", null, any()) }
    }

    @Test
    fun depositInstructionsKeepTheExactAmountWhenQuoteFiatIsUnavailable() = runTest(dispatcher) {
        val quote = depositQuote(Instant.parse("2100-01-01T00:00:00Z"), amountInUsd = BigDecimal.ZERO)
        val quotes = MutableStateFlow<SwapQuoteData?>(SwapQuoteData.Success(quote))
        val confirmation = checkNotNull(startedVm(quotes = quotes).state.value)
        assertEquals(stringResByNumber(AMOUNT_IN), confirmation.amount)
        assertEquals(stringRes(R.string.private_quote_estimate_unavailable), confirmation.amountFiat)
        assertTrue(confirmation.fundingEnabled)
    }

    @Test
    fun sentReusesOnlyTheAcknowledgedNearPublicationAndOpensActivity() = runTest(dispatcher) {
        val quote = SwapOutputProvenanceFixture.status(
            origin = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
            destination = SwapAssetTestFixture.zecAsset(),
            deposit = DEPOSIT_ADDRESS,
            mode = SwapType.FLEX_INPUT,
            hasExecutedAmount = false,
            hasExecutedUsd = false,
        ).quote
        val writeAccess = WalletWriteAccess()
        val owner = IncomingSwapOwner(EditAccountFixtures.zodl(), writeAccess.token())
        val publication = SwapQuoteData.Success(quote, owner)
        val replacementOwner = owner.copy(account = EditAccountFixtures.keystone())
        val replacement = publication.copy(incomingOwner = replacementOwner)
        val quotes = MutableStateFlow<SwapQuoteData?>(publication)
        val writes = trackingStorage(true, false, true)
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = startedVm(metadata = writes, router = router, quotes = quotes, walletWriteAccess = writeAccess)

        val originalSent = requireNotNull(vm.state.value).primaryButton.onClick
        quotes.value = replacement
        originalSent()
        verify(exactly = 0) { router.replaceAll(ActivityHistoryArgs) }
        runCurrent()
        // Replacement needs its own acknowledgement. The first refused write leaves it retryable.
        assertNull(vm.state.value)
        requireNotNull(vm.dialogState.value?.positive).onClick()
        runCurrent()

        val sent = requireNotNull(vm.state.value).primaryButton.onClick
        sent()
        sent()
        coVerify(exactly = 1) {
            writes.markTxAsSwap(
                DEPOSIT_ADDRESS, "near", any(), any(), any(), any(), any(), SwapMode.FLEX_INPUT,
                SwapStatus.PENDING, quote.reviewedIdentity(), null, owner.account, owner.walletWriteToken,
            )
        }
        coVerify(exactly = 2) {
            writes.markTxAsSwap(
                DEPOSIT_ADDRESS, "near", any(), any(), any(), any(), any(), SwapMode.FLEX_INPUT,
                SwapStatus.PENDING, quote.reviewedIdentity(), null, replacementOwner.account, owner.walletWriteToken,
            )
        }
        verify(exactly = 1) { router.replaceAll(ActivityHistoryArgs) }
    }

    @Test
    fun sentUsesTheFirstAcknowledgementEvenWhenAnotherWriteWouldBeRefused() = runTest(dispatcher) {
        val writes = trackingStorage(true, false)
        val router = mockk<NavigationRouter>(relaxed = true)
        val vm = startedVm(metadata = writes, router = router)
        requireNotNull(vm.state.value).primaryButton.onClick()
        verify(exactly = 1) { router.replaceAll(ActivityHistoryArgs) }
        coVerify(exactly = 1) {
            writes.markTxAsSwap(
                any(), any(), any(), any(), any(), any(), any(), any(), any(), any<String>(), any(), any(), any(),
            )
        }
    }

    @Test
    fun rollingTheClockBackCannotRestoreObservedOrElapsedFunding() = runTest(dispatcher) {
        val deadline = Instant.parse("2100-01-01T00:00:00Z")
        var now = deadline - 2_000.milliseconds
        val clock = object : Clock { override fun now() = now }
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val vm = startedVm(copyToClipboard = copy, deadline = deadline, clock = clock,
            elapsed = { testScheduler.currentTime })
        val beforeExpiry = requireNotNull(vm.state.value)
        assertTrue(beforeExpiry.fundingEnabled)
        now -= 10_000.milliseconds
        advanceTimeBy(2_001)
        runCurrent()
        assertFalse(requireNotNull(vm.state.value).fundingEnabled)
        beforeExpiry.copyButton.onClick()
        verify(exactly = 0) { copy(any<String>()) }

        val observed = SwapQuoteData.Success(depositQuote(deadline))
        assertTrue(observed.canFund(deadline - 2_000.milliseconds, 0))
        assertFalse(observed.canFund(deadline, 1))
        assertFalse(observed.canFund(now, 2))
    }

    @Test
    fun expiredFundingKeepsTrackingActionAndBlocksDepositSharing() = runTest(dispatcher) {
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val cancel = mockk<CancelSwapQuoteUseCase>(relaxed = true)
        val vm = startedVm(
            copyToClipboard = copy,
            shareQR = share,
            deadline = Instant.parse("2000-01-01T00:00:00Z"),
            cancelSwapQuote = cancel,
        )
        val state = requireNotNull(vm.state.value)
        assertFalse(state.fundingEnabled)
        val back = requireNotNull(state.expiredBackButton)
        assertEquals(stringRes(co.electriccoin.zcash.ui.design.R.string.general_back), back.text)
        back.onClick()
        verify(exactly = 1) { cancel() }
        requireNotNull(state.expiryMessage)
        state.copyButton.onClick()
        state.shareButton.onClick()
        state.onAmountClick()
        runCurrent()
        verify(exactly = 0) { copy(any<String>()) }
        coVerify(exactly = 0) { share(any(), any(), any(), any(), any()) }
    }

    @Test
    fun aStagedDepositQrRequiresTheSameVisitAndUnexpiredQuote() = runTest(dispatcher) {
        StageChange.entries.forEach { assertStagedShare(it) }
    }

    private suspend fun TestScope.assertStagedShare(change: StageChange) {
        val quotes = MutableStateFlow<SwapQuoteData?>(null)
        val context = mockk<Context> {
            every { cacheDir } returns directory.root
            every { startActivity(any()) } answers { }
        }
        val intent = mockk<Intent>()
        val versionInfo = mockk<GetVersionInfoProvider> { every { this@mockk() } returns mockk() }
        val shareImage = ShareImageUseCase(context, versionInfo, WalletWriteAccess()).apply {
            scheduleCleanup = {}
        }
        val deadline = Instant.parse("2100-01-01T00:00:00Z")
        val clock = AtomicReference(deadline - 1.milliseconds)
        val access = AppAccessSession().apply { unlock() }
        val entry = ActiveNavigationEntry("deposit", "Deposit")
        val active = MutableStateFlow<ActiveNavigationEntry?>(entry)
        val router = mockk<NavigationRouter> { every { activeEntry } returns active }
        val shared = CompletableDeferred<Boolean>()
        val bitmap = mockk<Bitmap> {
            every { compress(any(), any(), any()) } answers {
                thirdArg<OutputStream>().write(1)
                when (change) {
                    StageChange.CLEAR -> quotes.value = null
                    StageChange.REPLACE -> quotes.value = SwapQuoteData.Success(depositQuote(deadline))
                    StageChange.EXPIRE -> clock.set(deadline)
                    StageChange.RELOCK -> {
                        access.lock()
                        access.unlock()
                    }
                    StageChange.RETURN -> {
                        active.value = ActiveNavigationEntry("help", "Deposit help")
                        active.value = entry.copy(routeActivation = 2, foregroundActivation = 2)
                    }
                    StageChange.NONE -> Unit
                }
                true
            }
        }
        val share = mockk<ShareQRUseCase> {
            coEvery { this@mockk(any(), any(), any(), any(), any(), any()) } coAnswers {
                val isAllowed = arg<() -> Boolean>(5)
                val launched = shareImage(
                    bitmap,
                    sharePickerText = "Synthetic deposit QR",
                    filePrefix = "swap_deposit_address_",
                    fileSuffix = ".png",
                    isAllowed = isAllowed,
                )
                shared.complete(launched)
                launched
            }
        }
        mockkObject(FileShareUtil)
        try {
            every {
                FileShareUtil.newShareContentIntent(context, any<File>(), any(), any(), any(), any())
            } returns intent
            val stagingClock = object : Clock {
                override fun now() = clock.get()
            }
            val vm = startedVm(
                shareQR = share, quotes = quotes, deadline = deadline, clock = stagingClock, access = access,
                router = router, sourceEntryId = entry.id,
            )
            requireNotNull(vm.state.value).shareButton.onClick()

            val allowed = change == StageChange.NONE
            assertEquals(allowed, shared.await())
            verify(exactly = if (allowed) 1 else 0) { context.startActivity(intent) }
            val files = directory.root.walkTopDown().filter { it.isFile }.toList()
            if (!allowed) assertTrue(files.isEmpty())
            files.forEach { assertTrue(it.delete()) }
            if (change == StageChange.CLEAR) {
                runCurrent()
                assertNull(vm.state.value)
            }
        } finally {
            unmockkObject(FileShareUtil)
        }
    }

    private fun TestScope.startedVm(
        copyToClipboard: CopyToClipboardUseCase = mockk(relaxed = true),
        shareQR: ShareQRUseCase = mockk(relaxed = true),
        router: co.electriccoin.zcash.ui.NavigationRouter = FakeNavigationRouter(),
        metadata: MetadataRepository = trackingStorage(true),
        deadline: Instant = Instant.parse("2100-01-01T00:00:00Z"),
        quotes: MutableStateFlow<SwapQuoteData?> = MutableStateFlow(null),
        clock: Clock = Clock.System,
        access: AppAccessSession = AppAccessSession().apply { unlock() },
        elapsed: () -> Long = { 0L },
        walletWriteAccess: WalletWriteAccess = WalletWriteAccess(),
        sourceEntryId: String? = null,
        cancelSwapQuote: CancelSwapQuoteUseCase = mockk(relaxed = true),
    ): ORSwapConfirmationVM {
        if (quotes.value == null) quotes.value = SwapQuoteData.Success(depositQuote(deadline))
        val swapRepository =
            mockk<SwapRepository> {
                every { this@mockk.quote } returns quotes
                every { clearIfCurrent(any()) } answers {
                    val expected = firstArg<SwapQuoteData.Success>()
                    quotes.value === expected && quotes.compareAndSet(expected, null)
                }
            }
        val vm =
            ORSwapConfirmationVM(
                swapRepository = swapRepository,
                cancelSwapQuote = cancelSwapQuote,
                copyToClipboard = copyToClipboard,
                navigationRouter = router,
                saveORSwap = SaveORSwapUseCase(swapRepository, metadata, router, walletWriteAccess),
                shareQR = shareQR,
                appAccessSession = access,
                sourceEntryId = sourceEntryId,
            ).also { it.clock = clock; it.elapsedRealtime = elapsed }
        backgroundScope.launch { vm.state.collect { } }
        runCurrent()
        return vm
    }

    private enum class StageChange { CLEAR, REPLACE, EXPIRE, RELOCK, RETURN, NONE }

    private fun trackingStorage(vararg results: Boolean) = mockk<MetadataRepository> {
        coEvery { getSwapMetadata(any(), any()) } returns null
        coEvery {
            markTxAsSwap(any(), any(), any(), any(), any(), any(), any(), any(), SwapStatus.PENDING,
                any<String>(), any(), any(), any())
        } returnsMany results.toList()
    }

    private fun depositQuote(deadline: Instant, amountInUsd: BigDecimal = BigDecimal.ONE) =
            FakeSwapQuote(
                originAsset = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc"),
                destinationAsset = SwapAssetTestFixture.zecAsset(),
                mode = SwapMode.FLEX_INPUT,
                amountIn = AMOUNT_IN,
                amountInFormatted = AMOUNT_IN,
                amountInUsd = amountInUsd,
                amountOutFormatted = BigDecimal.ONE,
                depositAddress = DEPOSIT_ADDRESS,
                destinationAddress = "u1destination",
                refundAddress = "bc1refund",
                deadline = deadline,
            )
}

private const val DEPOSIT_ADDRESS = "bc1depositaddress"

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
