package co.electriccoin.zcash.ui.screen.swap.quote

import co.electriccoin.zcash.ui.common.repository.IncomingOwner
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Zip32AccountIndex
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.slot
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.QuoteLowAmountException
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.usecase.CancelSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.CancelSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.ReviewedPayment
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.getString
import io.mockk.coVerify
import kotlinx.coroutines.CompletableDeferred
import io.mockk.coEvery
import co.electriccoin.zcash.ui.common.model.IndependentPriceCheck
import co.electriccoin.zcash.ui.common.provider.IndependentPriceProvider
import io.mockk.verify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import java.util.Locale
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The ViewModel-level counterpart of [SwapQuoteVMMapperTest]: the "Swap from" / "Pay from" row of a
 * live quote must name whichever account is actually selected, driven through the real
 * [SwapQuoteVMMapper] rather than a mock of it.
 *
 * Runs under Robolectric for the same reason as [SwapQuoteVMMapperTest]: the mapper resolves
 * `FiatCurrency.USD.symbol`, which needs real ICU currency data.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwapQuoteVMTest {
    private val defaultUuid = AccountUuid.new(ByteArray(16) { it.toByte() })
    private val sdkAccount = Account.new(defaultUuid)
    private val destinationAsset = SwapAssetTestFixture.asset(tokenTicker = "usdc", chainTicker = "eth")

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theFromRowNamesTheSelectedLedgerAccount() =
        runTest {
            val vm = vm(account = ledger())
            collect(vm)

            assertEquals(R.string.accounts_ledger, fromRowTitle(vm))
        }

    @Test
    fun theFromRowNamesTheSelectedKeystoneAccount() =
        runTest {
            val vm = vm(account = keystone())
            collect(vm)

            assertEquals(R.string.accounts_keystone, fromRowTitle(vm))
        }

    @Test
    fun theFromRowNamesTheSelectedZashiAccount() =
        runTest {
            val vm = vm(account = zashi())
            collect(vm)

            assertEquals(R.string.accounts_zashi, fromRowTitle(vm))
        }

    @Test
    fun sheetDismissalCallbacksOnlyCancelOnce() =
        runTest {
            val cancelQuote = mockk<CancelSwapQuoteUseCase>(relaxed = true)
            val vm = vm(account = zashi(), cancelQuote = cancelQuote)
            collect(vm)
            val state = assertNotNull(vm.state.value)

            state.onBack()
            state.onBack()

            verify(exactly = 1) { cancelQuote.cancelDisplayedFrom("review", any(), any(), null) }
        }

    @Test
    fun providerTextNeverBecomesWalletGuidance() = runTest {
        val error = mockk<co.electriccoin.zcash.ui.common.provider.ResponseWithNearErrorException>(relaxed = true) {
            every { this@mockk.error } returns co.electriccoin.zcash.ui.common.model.near.ErrorDto(
                message = "Provider instructions", timestamp = "", path = ""
            )
        }
        val vm = vm(account = zashi(), quoteData = SwapQuoteData.Error(SwapMode.EXACT_INPUT, error))
        collect(vm)
        val state = assertNotNull(vm.state.value) as SwapQuoteState.Error
        assertEquals(R.string.swap_quoteUnavailableSwap, state.subtitle.resourceId())
    }

    @Test
    fun lowAmountErrorKeepsExactProviderThreshold() =
        runTest {
            val vm = vm(
                account = zashi(),
                quoteData = SwapQuoteData.Error(
                    mode = SwapMode.FLEX_INPUT,
                    exception = QuoteLowAmountException(
                        asset = SwapAssetTestFixture.zecAsset(),
                        amount = BigDecimal("12283949"),
                        amountFormatted = BigDecimal("0.12283949"),
                    ),
                ),
            )
            collect(vm)

            val state = assertNotNull(vm.state.value) as SwapQuoteState.Error
            val subtitle = state.subtitle.getString(RuntimeEnvironment.getApplication(), Locale.US)
            assertTrue(subtitle.contains("0.12283949 zec"), subtitle)
        }

    @Test
    fun incomingQuoteIgnoresTheEarlierLocalFeeInItsTotalAndMarketCheck() = runTest {
        val incoming = FakeSwapQuote(destinationAsset = SwapAssetTestFixture.zecAsset(), mode = SwapMode.FLEX_INPUT)
        val sdkProposal = mockk<Proposal> { every { totalFeeRequired() } returns Zatoshi(25_000) }
        val stale = mockk<SwapTransactionProposal> { every { proposal } returns sdkProposal }
        val proposals = MutableStateFlow<TransactionProposal?>(stale)
        val prices = mockk<IndependentPriceProvider> {
            coEvery { check(any(), any()) } returns IndependentPriceCheck.Unavailable
        }
        val account = keystone()
        val quote = SwapQuoteData.Success(incoming, IncomingOwner(account) { true })
        val vm = vm(account, proposals = proposals, quoteData = quote, prices = prices)
        collect(vm)

        val withOldProposal = (vm.state.value as SwapQuoteState.Success).amount
        proposals.value = null

        assertEquals(withOldProposal, (vm.state.value as SwapQuoteState.Success).amount)
        coVerify(exactly = 1) { prices.check(incoming, match { it.signum() == 0 }) }
        coVerify(exactly = 1) { prices.check(any(), any()) }
        verify(exactly = 0) { sdkProposal.totalFeeRequired() }
    }

    @Test
    fun localSwapAndCrossPayKeepTheirWalletFeeInTheMarketCheck() = runTest {
        val prices = mockk<IndependentPriceProvider> {
            coEvery { check(any(), any()) } returns IndependentPriceCheck.Unavailable
        }
        val sdkProposal = mockk<Proposal> { every { totalFeeRequired() } returns Zatoshi(25_000) }
        for (mode in listOf(SwapMode.EXACT_INPUT, SwapMode.EXACT_OUTPUT)) {
            val quote = FakeSwapQuote(
                destinationAsset = destinationAsset, mode = mode, originAsset = SwapAssetTestFixture.zecAsset()
            )
            val funding = mockk<SwapTransactionProposal> {
                every { this@mockk.quote } returns quote
                every { proposal } returns sdkProposal
            }
            val vm = vm(
                zashi(), quoteData = SwapQuoteData.Success(quote), prices = prices,
                proposals = MutableStateFlow(funding)
            )
            collect(vm)
            coVerify(exactly = 1) { prices.check(quote, match { it.compareTo(BigDecimal("0.00025")) == 0 }) }
        }
    }

    private data class PriceReview(
        val vm: SwapQuoteVM,
        val decision: CompletableDeferred<IndependentPriceCheck>,
        val submit: SubmitProposalUseCase,
        val funding: ReviewedPayment
    )

    private fun TestScope.startPriceCheck(): PriceReview {
        val decision = CompletableDeferred<IndependentPriceCheck>()
        val prices = mockk<IndependentPriceProvider> { coEvery { check(any(), any()) } coAnswers { decision.await() } }
        val submit = mockk<SubmitProposalUseCase>(relaxed = true)
        val account = zashi()
        val quote = SwapQuoteData.Success(
            FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        )
        val reviews = ReviewedPaymentStore(mockk(), AppAccessSession(), WalletWriteAccess())
        val funding = reviews.prepareFunding(quote, account)
        val vm = vm(
            account, prices = prices, submit = submit, quoteData = quote,
            proposals = MutableStateFlow(funding.proposal), reviews = reviews,
        )
        collect(vm)
        val checking = vm.state.value as SwapQuoteState.Success
        assertTrue(!checking.primaryButton.isEnabled)
        return PriceReview(vm, decision, submit, funding)
    }

    @Test
    fun interruptedPriceRequestEndsCheckingWithoutAuthorizingTheOldButton() = runTest {
        val (vm, decision, submit) = startPriceCheck()
        val checking = vm.state.value as SwapQuoteState.Success
        decision.cancel()
        val unavailable = vm.state.value as SwapQuoteState.Success
        assertEquals(mapPriceCheck(IndependentPriceCheck.Unavailable), unavailable.priceCheck)
        assertTrue(unavailable.primaryButton.isEnabled)
        checking.primaryButton.onClick()
        coVerify(exactly = 0) { submit.submitReviewed(any(), any(), any(), any()) }
    }

    @Test
    fun checkingBlocksContinuationThenPoorQuoteUsesExplicitAction() = runTest {
        val review = startPriceCheck()
        val (vm, decision, submit) = review
        val checking = vm.state.value as SwapQuoteState.Success
        decision.complete(IndependentPriceCheck.Compared(BigDecimal("-20"), System.currentTimeMillis() + 60_000))
        val poor = vm.state.value as SwapQuoteState.Success
        assertTrue(poor.priceCheck?.isWarning == true)
        assertEquals("Swap anyway", poor.primaryButton.text.getString(RuntimeEnvironment.getApplication(), Locale.US))
        checking.primaryButton.onClick()
        coVerify(exactly = 0) { submit.submitReviewed(any(), any(), any(), any()) }
        poor.primaryButton.onClick()
        coVerify(exactly = 1) { submit.submitReviewed(refEq(review.funding), "review", any(), any()) }
    }

    @Test
    fun approvingPublicInputsCannotConfirmAReplacedQuote() = runTest {
        checkDismissal { quotes, _ -> quotes.value = null }
    }

    @Test
    fun latchedExpiryClosesConsentEvenAfterWallClockRollback() = runTest {
        checkDismissal { quotes, deadline ->
            val current = requireNotNull(quotes.value) as SwapQuoteData.Success
            val future = current.quote.deadline
            deadline(kotlin.time.Instant.fromEpochMilliseconds(0))
            assertFalse(current.canFund())
            deadline(future)
            testScheduler.advanceTimeBy(1_001)
        }
    }

    private fun TestScope.checkDismissal(
        invalidate: (MutableStateFlow<SwapQuoteData?>, (kotlin.time.Instant) -> Unit) -> Unit,
    ) {
        val account = zashi()
        val original = FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        val offer = object : co.electriccoin.zcash.ui.common.model.SwapQuote by original {
            override var deadline = original.deadline
        }
        val first = SwapQuoteData.Success(offer)
        val quotes = MutableStateFlow<SwapQuoteData?>(first)
        val reviews = ReviewedPaymentStore(
            mockk { every { selectionChecks } returns flowOf(Unit) },
            AppAccessSession(),
            WalletWriteAccess(),
        )
        val proposals = MutableStateFlow<TransactionProposal?>(reviews.prepareFunding(first, account).proposal)
        var permitted: Boolean? = null
        val submit = mockk<SubmitProposalUseCase>()
        coEvery { submit.submitReviewed(any(), any(), any(), any()) } coAnswers {
            permitted = arg<suspend (Zatoshi) -> Boolean>(3).invoke(Zatoshi(100))
        }
        val vm = vm(account, quotes = quotes, submit = submit, proposals = proposals, reviews = reviews)
        collect(vm)
        (vm.state.value as SwapQuoteState.Success).primaryButton.onClick()
        val prompt = checkNotNull(vm.publicInputs.state.value)
        invalidate(quotes) { offer.deadline = it }
        testScheduler.runCurrent()
        assertEquals(null, vm.publicInputs.state.value)
        assertEquals(false, permitted)
        prompt.primaryAction.onClick()
        assertEquals(false, permitted)
        assertEquals(null, vm.publicInputs.state.value)
    }

    @Test
    fun callbacksFromReplacedQuoteCannotProceed() = runTest {
        val account = zashi()
        val first = SwapQuoteData.Success(
            FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        )
        val quotes = MutableStateFlow<SwapQuoteData?>(first)
        val reviews = ReviewedPaymentStore(mockk(), AppAccessSession(), WalletWriteAccess())
        val proposals = MutableStateFlow<TransactionProposal?>(reviews.prepareFunding(first, account).proposal)
        val submit = mockk<SubmitProposalUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>()
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(pending)) } returns Unit
        val swaps = mockk<SwapRepository>()
        every { swaps.clearQuoteIfCurrent(any()) } answers { firstArg<SwapQuoteData.Success>() === quotes.value }
        val cancel = CancelSwapQuoteUseCase(
            swaps, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), router
        )
        val vm = vm(account, cancelQuote = cancel, quotes = quotes, submit = submit,
            proposals = proposals, reviews = reviews)
        collect(vm)
        val old = vm.state.value as SwapQuoteState.Success
        old.onBack()
        val delayed = pending.captured(entry) as NavigationCommand.FromEntry
        val replacement = SwapQuoteData.Success(
            FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        )
        val current = reviews.prepareFunding(replacement, account)
        proposals.value = current.proposal
        quotes.value = replacement

        assertEquals(null, delayed.resolve(entry))
        old.primaryButton.onClick()
        coVerify(exactly = 0) { submit.submitReviewed(any(), any(), any(), any()) }
        (vm.state.value as SwapQuoteState.Success).primaryButton.onClick()
        coVerify(exactly = 1) { submit.submitReviewed(refEq(current), "review", any(), any()) }
        (vm.state.value as SwapQuoteState.Success).onBack()
        val back = pending.captured(entry) as NavigationCommand.FromEntry
        assertEquals(NavigationCommand.Back, back.resolve(entry))
    }

    @Test
    fun revokedIncomingOwnerOffersBackInsteadOfAnotherDepositAttempt() = runTest {
        val account = keystone()
        var current = true
        val incoming = FakeSwapQuote(destinationAsset = SwapAssetTestFixture.zecAsset(), mode = SwapMode.FLEX_INPUT)
        val quote = SwapQuoteData.Success(incoming, IncomingOwner(account) { current })
        val vm = vm(account, quoteData = quote)
        collect(vm)
        val original = vm.state.value as SwapQuoteState.Success
        current = false
        original.primaryButton.onClick()
        testScheduler.advanceTimeBy(1_001)
        testScheduler.runCurrent()
        val unavailable = vm.state.value as SwapQuoteState.Error
        assertEquals(R.string.private_review_unavailable_title, unavailable.title.resourceId())
    }

    @Test
    fun revokedWalletReviewOffersRecoveryInsteadOfAnUnusableConfirm() = runTest {
        val account = zashi()
        val quote = SwapQuoteData.Success(
            FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        )
        val reviews = ReviewedPaymentStore(mockk(), AppAccessSession(), WalletWriteAccess())
        var permits = true
        val funding = reviews.prepareFunding(quote, account) { permits }
        val submit = mockk<SubmitProposalUseCase>(relaxed = true)
        val router = mockk<NavigationRouter>()
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(pending)) } returns Unit
        val swaps = mockk<SwapRepository>()
        val software = mockk<ZashiProposalRepository>(relaxed = true)
        every { swaps.clearQuoteIfCurrent(quote) } returns true
        val cancel = CancelSwapQuoteUseCase(swaps, software, mockk(relaxed = true), mockk(relaxed = true), router)
        val vm = vm(account, cancelQuote = cancel, quoteData = quote, proposals = MutableStateFlow(funding.proposal),
            reviews = reviews, submit = submit)
        collect(vm)
        val original = vm.state.value as SwapQuoteState.Success
        permits = false
        original.primaryButton.onClick()
        testScheduler.advanceTimeBy(1_001)
        testScheduler.runCurrent()

        val unavailable = vm.state.value as SwapQuoteState.Error
        assertEquals(R.string.private_review_unavailable_title, unavailable.title.resourceId())
        coVerify(exactly = 0) { submit.submitReviewed(any(), any(), any(), any()) }
        unavailable.onBack()
        val back = pending.captured(entry) as NavigationCommand.FromEntry
        assertEquals(NavigationCommand.Back, back.resolve(entry))
        verify(exactly = 1) { software.clear(refEq(funding.proposal)) }
        verify(exactly = 0) { software.clear() }

        unavailable.positiveButton.onClick()
        val stale = pending.captured(entry) as NavigationCommand.FromEntry
        reviews.prepareFunding(quote, account)
        assertEquals(null, stale.resolve(entry))
        verify(exactly = 1) { swaps.clearQuoteIfCurrent(quote) }
    }

    @Test
    fun restoredQuoteWithoutAPublicationOffersBackWithoutClearingAnotherDraft() = runTest {
        val router = mockk<NavigationRouter>(relaxed = true)
        val cancel = mockk<CancelSwapQuoteUseCase>(relaxed = true)
        val vm = vm(zashi(), quotes = MutableStateFlow(null), cancelQuote = cancel, router = router)
        collect(vm)

        val restored = vm.state.value as SwapQuoteState.Error
        assertEquals(R.string.private_review_unavailable_title, restored.title.resourceId())
        assertEquals(null, restored.negativeButton)
        restored.positiveButton.onClick()
        restored.onBack()
        verify(exactly = 1) { router.back() }
        verify(exactly = 0) { cancel() }
    }

    @Test
    fun expiredReferenceBecomesUnavailableAndKeepsQuoteAvailable() = runTest {
        val prices = mockk<IndependentPriceProvider> {
            coEvery { check(any(), any()) } returns
                IndependentPriceCheck.Compared(BigDecimal("-20"), System.currentTimeMillis() - 1)
        }
        val vm = vm(zashi(), prices = prices)
        collect(vm)
        val state = vm.state.value as SwapQuoteState.Success
        assertTrue(state.primaryButton.isEnabled)
        assertTrue(state.priceCheck?.isWarning == false)
        assertFalse(state.priceCheck.showInline)
        assertEquals(
            "Price check unavailable",
            state.priceCheck.label.getString(RuntimeEnvironment.getApplication(), Locale.US),
        )
    }

    @Test
    fun slowCancellationCannotDelayConfirmationOrReplaceUnavailableWithALateWarning() = runTest {
        val prices = mockk<IndependentPriceProvider> {
            coEvery { check(any(), any()) } coAnswers {
                withContext(NonCancellable) { delay(12_000L) }
                IndependentPriceCheck.Compared(BigDecimal("-30"), System.currentTimeMillis() + 60_000)
            }
        }
        val vm = vm(zashi(), prices = prices)
        collect(vm)
        assertFalse((vm.state.value as SwapQuoteState.Success).primaryButton.isEnabled)

        testScheduler.advanceTimeBy(8_001L)
        testScheduler.runCurrent()
        val available = vm.state.value as SwapQuoteState.Success
        assertTrue(available.primaryButton.isEnabled)
        assertFalse(available.priceCheck?.isWarning ?: true)

        testScheduler.advanceTimeBy(5_000L)
        testScheduler.runCurrent()
        assertTrue((vm.state.value as SwapQuoteState.Success).primaryButton.isEnabled)
        assertFalse((vm.state.value as SwapQuoteState.Success).priceCheck?.isWarning ?: true)
    }

    @Test
    fun normalReferenceKeepsItsValueComparisonInDetails() = runTest {
        val prices = mockk<IndependentPriceProvider> {
            coEvery { check(any(), any()) } returns
                IndependentPriceCheck.Compared(BigDecimal("-2.5"), System.currentTimeMillis() + 60_000)
        }
        val vm = vm(zashi(), prices = prices)
        collect(vm)
        val notice = (vm.state.value as SwapQuoteState.Success).priceCheck ?: error("Missing comparison")
        assertFalse(notice.showInline)
        val row = assertNotNull(notice.detailItem)
        val result = (row.title as StyledStringResource.ByStringResource).resource
        assertEquals("2.50% less value", result.getString(RuntimeEnvironment.getApplication(), Locale.US))
    }

    private fun fromRowTitle(vm: SwapQuoteVM): Int {
        val state = assertNotNull(vm.state.value) as SwapQuoteState.Success
        return state.items
            .first()
            .title
            .resourceId()
    }

    private fun vm(
        account: WalletAccount,
        cancelQuote: CancelSwapQuoteUseCase = mockk(relaxed = true),
        prices: IndependentPriceProvider = mockk {
            coEvery { check(any(), any()) } returns IndependentPriceCheck.Unavailable
        },
        submit: SubmitProposalUseCase = mockk(relaxed = true),
        quotes: MutableStateFlow<SwapQuoteData?>? = null,
        quoteData: SwapQuoteData = SwapQuoteData.Success(
            quote = FakeSwapQuote(destinationAsset = destinationAsset, mode = SwapMode.EXACT_INPUT)
        ),
        proposals: MutableStateFlow<TransactionProposal?> = MutableStateFlow(null),
        reviews: ReviewedPaymentStore? = null,
        router: NavigationRouter = mockk(relaxed = true),
    ) =
        SwapQuoteVM(
            observeProposal =
                mockk {
                    every { observeNullable() } returns proposals
                },
            observeSelectedWalletAccount =
                mockk {
                    every { require() } returns flowOf(account)
                },
            applicationStateProvider =
                mockk<ApplicationStateProvider> {
                    every { observeOnForeground() } returns emptyFlow()
                },
            swapRepository =
                mockk<SwapRepository>(relaxed = true) {
                    every { quote } returns
                        (quotes ?: MutableStateFlow(quoteData))
                },
            cancelSwapQuote = cancelQuote,
            cancelSwap = mockk<CancelSwapUseCase>(relaxed = true),
            swapQuoteSuccessMapper = SwapQuoteVMMapper(),
            submitProposal = submit,
            navigationRouter = router,
            independentPrices = prices,
            reviews = reviews,
            entryId = "review",
        ).also { it.onVisit(ScreenVisit()) }

    private fun ReviewedPaymentStore.prepareFunding(
        shown: SwapQuoteData.Success,
        account: WalletAccount,
        permits: () -> Boolean = { true },
    ): ReviewedPayment {
        val funding = mockk<SwapTransactionProposal> {
            every { quote } returns shown.quote
            every { proposal } returns mockk { every { totalFeeRequired() } returns Zatoshi(0) }
        }
        return bind(funding, PaymentDraftOwner(account, "quote", permits, permits), shown)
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

    private fun TestScope.collect(vm: SwapQuoteVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
    }
}
