package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.repository.OwnedPaymentDraftRepository
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.datasource.FreshShieldedAddressUnavailableException
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchException
import co.electriccoin.zcash.ui.common.model.SwapQuoteMismatchType
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.SwapAssetsData
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import io.mockk.MockKMatcherScope
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.Test
import java.math.BigDecimal
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertFailsWith

/**
 * Coverage of [RequestSwapQuoteUseCase]'s orchestration: for each public request method, both account
 * types on the proposal-creating paths and every failure branch (TEX-unsupported, insufficient-funds,
 * generic). Driven via the public methods with runBlocking — the use case manages its own dispatchers
 * (the NEAR data-source test uses the same pattern). Quote validation itself now lives in
 * [co.electriccoin.zcash.ui.common.repository.SwapRepository] and is covered by its test.
 *
 * Notes on cells deliberately not enumerated: flex input never creates a proposal, so it has no
 * account/failure cells; and a Zashi account never produces a TEX-unsupported error, so that cell is
 * meaningless.
 */
@Suppress("TooManyFunctions", "LargeClass")
class RequestSwapQuoteUseCaseTest {
    private val zec = SwapAssetTestFixture.zecAsset()
    private val btc = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")

    private val navigationRouter = mockk<NavigationRouter>(relaxed = true)
    private val navigateToError = mockk<NavigateToErrorUseCase>(relaxed = true)
    private val zashiProposalRepository = mockk<ZashiProposalRepository>(relaxed = true)
    private val keystoneProposalRepository = mockk<KeystoneProposalRepository>(relaxed = true)
    private val ledgerProposalPipeline = mockk<LedgerProposalPipeline>(relaxed = true)
    private val swapRepository = mockk<SwapRepository>(relaxed = true)
    private val accountDataSource = mockk<AccountDataSource>()
    private val synchronizer = mockk<Synchronizer>()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val dispatcher = StandardTestDispatcher()

    @OptIn(ExperimentalCoroutinesApi::class)
    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        navigationRouter.collectQuoteCommands()
        val proposals = MutableStateFlow<TransactionProposal?>(null)
        every { zashiProposalRepository.transactionProposal } returns proposals
        every { keystoneProposalRepository.transactionProposal } returns proposals
        every { ledgerProposalPipeline.transactionProposal } returns proposals
        val repositories: List<OwnedPaymentDraftRepository> =
            listOf(zashiProposalRepository, keystoneProposalRepository, ledgerProposalPipeline)
        repositories.forEach { repository ->
            coEvery { repository.preparePayment(match { it is PaymentDraft.Swap }, any()) } coAnswers {
                mockk<SendTransactionProposal>().also { proposals.value = it }
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    // region requestExactInput — proposal happy + failures

    @Test
    fun differentDisplayedAndFundedZecAmountsStopBeforeProposalCreation() = runBlocking {
        val quote = swapQuote(zec, btc, amountInFormatted = BigDecimal("0.1"), amountIn = BigDecimal("100000000"))
        useCase(quote, zodl()).exactInput()
        coVerify(exactly = 0) { zashiProposalRepository.preparePayment(any(), any()) }
        assertNavigatedToError()
    }

    @Test
    fun exactInputZashiCreatesProposalAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            coVerify {
                zashiProposalRepository.preparePayment(exactInputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun publicOnlyUnifiedDepositStopsBeforeHardwarePreparation() = runBlocking {
        val request = useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone())
        coEvery { synchronizer.isTPQAddress(any()) } returns true
        request.exactInput()
        coVerify { synchronizer.isTPQAddress(any()) }
        coVerify(exactly = 0) { keystoneProposalRepository.preparePayment(any(), any()) }
        verify { swapRepository.clearIfCurrent(any()) }
    }

    @Test
    fun exactInputKeystonePreparesOwnedPaymentAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            coVerify {
                keystoneProposalRepository.preparePayment(exactInputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun exactInputLedgerPreparesOwnedPaymentAndForwards() =
        runBlocking {
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            coVerify {
                ledgerProposalPipeline.preparePayment(exactInputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun exactInputZashiInsufficientFunds() =
        runBlocking {
            coEvery {
                zashiProposalRepository.preparePayment(exactInputDraft(), any())
            } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactInputKeystoneInsufficientFunds() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactInputDraft(), any())
            } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactInputLedgerInsufficientFundsPreservesUnrelatedProposals() =
        runBlocking {
            coEvery {
                ledgerProposalPipeline.preparePayment(exactInputDraft(), any())
            } throws
                InsufficientFundsException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToInsufficientFunds()
            verify(exactly = 0) { ledgerProposalPipeline.clear() }
            verify(exactly = 0) { keystoneProposalRepository.clear() }
            verify(exactly = 0) { zashiProposalRepository.clear() }
        }

    @Test
    fun exactInputKeystoneTexUnsupported() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactInputDraft(), any())
            } throws
                TexUnsupportedOnKSException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToTexUnsupported()
        }

    @Test
    fun exactInputLedgerTexUnsupportedNamesTheLedgerInTheCopy() =
        runBlocking {
            coEvery {
                ledgerProposalPipeline.preparePayment(exactInputDraft(), any())
            } throws
                TexUnsupportedOnKSException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToTexUnsupported(isLedger = true)
            verify(exactly = 0) { ledgerProposalPipeline.clear() }
        }

    @Test
    fun exactInputZashiGenericError() =
        runBlocking {
            coEvery {
                zashiProposalRepository.preparePayment(exactInputDraft(), any())
            } throws TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), zodl()).exactInput()
            assertNavigatedToError()
        }

    @Test
    fun exactInputKeystoneGenericError() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactInputDraft(), any())
            } throws TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), keystone()).exactInput()
            assertNavigatedToError()
        }

    @Test
    fun exactInputLedgerGenericErrorPreservesUnrelatedProposals() =
        runBlocking {
            coEvery {
                ledgerProposalPipeline.preparePayment(exactInputDraft(), any())
            } throws TestException()
            useCase(swapQuote(originAsset = zec, destinationAsset = btc), ledger()).exactInput()
            assertNavigatedToError()
            verify(exactly = 0) { ledgerProposalPipeline.clear() }
        }

    @Test
    fun exactInputRejectsNonIntegralProposalAmount() =
        runBlocking {
            // The zatoshi conversion happens before the account branch, so it is account-independent.
            useCase(swapQuote(originAsset = zec, destinationAsset = btc, amountIn = BigDecimal("100.5")), zodl())
                .exactInput()
            assertNavigatedToError()
        }

    // endregion
    // region requestExactOutput — proposal happy + failures

    @Test
    fun exactOutputZashiCreatesProposalAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), zodl()).exactOutput()
            coVerify {
                zashiProposalRepository.preparePayment(exactOutputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputKeystonePreparesOwnedPaymentAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), keystone()).exactOutput()
            coVerify {
                keystoneProposalRepository.preparePayment(exactOutputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputLedgerPreparesOwnedPaymentAndForwards() =
        runBlocking {
            useCase(exactOutputQuote(), ledger()).exactOutput()
            coVerify {
                ledgerProposalPipeline.preparePayment(exactOutputDraft(), any())
            }
            assertForwardedToQuote()
        }

    @Test
    fun exactOutputZashiInsufficientFunds() =
        runBlocking {
            coEvery {
                zashiProposalRepository.preparePayment(exactOutputDraft(), any())
            } throws
                InsufficientFundsException()
            useCase(exactOutputQuote(), zodl()).exactOutput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactOutputKeystoneInsufficientFunds() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactOutputDraft(), any())
            } throws
                InsufficientFundsException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToInsufficientFunds()
        }

    @Test
    fun exactOutputKeystoneTexUnsupported() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactOutputDraft(), any())
            } throws
                TexUnsupportedOnKSException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToTexUnsupported()
        }

    @Test
    fun exactOutputZashiGenericError() =
        runBlocking {
            coEvery {
                zashiProposalRepository.preparePayment(exactOutputDraft(), any())
            } throws TestException()
            useCase(exactOutputQuote(), zodl()).exactOutput()
            assertNavigatedToError()
        }

    @Test
    fun exactOutputKeystoneGenericError() =
        runBlocking {
            coEvery {
                keystoneProposalRepository.preparePayment(exactOutputDraft(), any())
            } throws TestException()
            useCase(exactOutputQuote(), keystone()).exactOutput()
            assertNavigatedToError()
        }

    @Test
    fun exactOutputRejectsNonIntegralProposalAmount() =
        runBlocking {
            useCase(exactOutputQuote(amountIn = BigDecimal("100.5")), zodl()).exactOutput()
            assertNavigatedToError()
        }

    // endregion
    // region requestFlexInputIntoZec — happy (no proposal, no account branch)

    @Test
    fun flexForwardsWithoutCreatingAProposal() =
        runBlocking {
            useCase(flexQuote()).flex()
            coVerify(exactly = 0) {
                zashiProposalRepository.preparePayment(exactInputDraft(), any())
            }
            coVerify(exactly = 0) {
                keystoneProposalRepository.preparePayment(exactInputDraft(), any())
            }
            assertForwardedToQuote()
        }

    /**
     * Flex-input quotes never reach [RequestSwapQuoteUseCase] through the public
     * flex entry point (it never asks for one), but a Ledger account's branch still guards against
     * one arriving with `createProposal = true` by throwing - the same defensive arm proposal
     * creation has always had for Keystone and Zashi.
     */
    @Test
    fun aFlexModeQuoteOnLedgerWithProposalCreationRequestedThrowsAndPreservesUnrelatedProposals() =
        runBlocking {
            useCase(flexQuote(), ledger()).exactInput()
            assertNavigatedToError()
            coVerify(exactly = 0) {
                ledgerProposalPipeline.preparePayment(exactInputDraft(), any())
            }
            verify(exactly = 0) { ledgerProposalPipeline.clear() }
            verify(exactly = 0) { keystoneProposalRepository.clear() }
            verify(exactly = 0) { zashiProposalRepository.clear() }
        }

    @Test
    fun exactInputMismatchOpensTheMismatchSheetInsteadOfTheQuote() =
        runBlocking {
            useCase(mismatchError(SwapMode.EXACT_INPUT, SwapQuoteMismatchType.REQUESTED_AMOUNT)).exactInput()

            verify(exactly = 1) { swapRepository.clearQuote() }
            verify {
                navigationRouter.forward(
                    match<SwapQuoteMismatchArgs> {
                        it.mismatchType == SwapQuoteMismatchType.REQUESTED_AMOUNT &&
                            it.mode == SwapMode.EXACT_INPUT &&
                            it.provider == "near" &&
                            it.originTokenTicker == zec.tokenTicker &&
                            it.originChainTicker == zec.chainTicker &&
                            it.destinationTokenTicker == btc.tokenTicker &&
                            it.destinationChainTicker == btc.chainTicker &&
                            it.depositAddress == "deposit-address"
                    }
                )
            }
            verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
            verify(exactly = 0) { navigateToError(any(), any()) }
        }

    @Test
    fun flexInputMismatchReportsTheSelectedAssetAsTheOrigin() =
        runBlocking {
            useCase(
                mismatchError(
                    mode = SwapMode.FLEX_INPUT,
                    type = SwapQuoteMismatchType.REFUND_ADDRESS,
                    origin = btc,
                    destination = zec
                )
            ).flex()

            verify {
                navigationRouter.forward(
                    match<SwapQuoteMismatchArgs> {
                        it.mismatchType == SwapQuoteMismatchType.REFUND_ADDRESS &&
                            it.originTokenTicker == btc.tokenTicker &&
                            it.destinationTokenTicker == zec.tokenTicker
                    }
                )
            }
            verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
        }

    /**
     * With the cancel sheet up there is nowhere to navigate, so the rejection stays in the repository's
     * quote — exactly like every other quote error — and surfaces once the sheet is dismissed.
     */
    @Test
    fun mismatchErrorIsKeptWhenTheSwapScreenIsGone() =
        runBlocking {
            useCase(mismatchError(SwapMode.EXACT_INPUT, SwapQuoteMismatchType.SWAP_TYPE))
                .requestExactInput(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    selectedAsset = btc,
                    slippage = BigDecimal("2"),
                    canNavigateToSwapQuote = { false }
                )

            verify(exactly = 0) { swapRepository.clearQuote() }
            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
        }

    /**
     * Only a rejection carrying the report context opens the mismatch sheet. One without it cannot be
     * built by the repository, so reaching this would be a routing bug: the request falls back to the
     * generic quote-error path instead of the sheet, and the rejection is reported to crash monitoring.
     */
    @Test
    fun mismatchWithoutReportContextFallsBackToTheGenericQuoteError() =
        runBlocking {
            useCase(
                SwapQuoteData.Error(
                    mode = SwapMode.EXACT_INPUT,
                    exception =
                        SwapQuoteMismatchException.Rejected(
                            type = SwapQuoteMismatchType.SWAP_TYPE,
                            message = "mismatch"
                        )
                )
            ).exactInput()

            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
            verify { navigationRouter.forward(SwapQuoteArgs) }
        }

    /** A plain quote failure is surfaced by the swap screen itself, not by the mismatch sheet. */
    @Test
    fun nonMismatchQuoteErrorsStillFollowTheOldPath() =
        runBlocking {
            useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException())).exactInput()

            verify(exactly = 0) { navigationRouter.forward(ofType<SwapQuoteMismatchArgs>()) }
            verify { navigationRouter.forward(SwapQuoteArgs) }
        }

    // endregion
    @Test
    fun incomingQuoteReadyBehindCancelSheetIsConsumedOnceOnDismissal() = runBlocking {
        val publication = SwapQuoteData.Success(flexQuote())
        val request = useCase(publication)
        var ready: SwapQuoteData? = null
        every { swapRepository.markReviewReady(publication) } answers { ready = publication; true }
        every { swapRepository.peekReview() } answers { ready }
        every { swapRepository.consumeReview(publication) } answers { ready.also { ready = null } }
        every { swapRepository.isReviewCurrent(publication) } returns true
        request.flex(visible = false)
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
        val resume = NavigateToSwapQuoteIfAvailableUseCase(swapRepository, navigationRouter)
        resume { }
        resume { }
        verify(exactly = 1) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun incomingQuotesUseIndependentShieldedRecipients() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.FLEX_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(requireFresh = true) } returnsMany
                listOf("shielded-first", "shielded-second")
            instance.flex()
            instance.flex()
            coVerify(exactly = 1) {
                swapRepository.requestFlexInputIntoZec(
                    amount = BigDecimal("1"),
                    refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    destinationAddress = "shielded-first",
                    originAsset = btc,
                    slippage = BigDecimal("2"),
                    owner = any()
                )
            }
            coVerify(exactly = 1) {
                swapRepository.requestFlexInputIntoZec(
                    amount = BigDecimal("1"),
                    refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    destinationAddress = "shielded-second",
                    originAsset = btc,
                    slippage = BigDecimal("2"),
                    owner = any()
                )
            }
        }

    @Test
    fun outgoingQuotesUseIndependentShieldedRefunds() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(requireFresh = true) } returnsMany
                listOf("refund-first", "refund-second")
            instance.exactInput()
            instance.exactInput()
            coVerify(exactly = 1) {
                swapRepository.requestExactInputQuote(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    refundAddress = "refund-first",
                    destinationAsset = btc,
                    slippage = BigDecimal("2"),
                    permitsWallet = any(),
                )
            }
            coVerify(exactly = 1) {
                swapRepository.requestExactInputQuote(
                    amount = BigDecimal("1"),
                    address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
                    refundAddress = "refund-second",
                    destinationAsset = btc,
                    slippage = BigDecimal("2"),
                    permitsWallet = any(),
                )
            }
        }

    @Test
    fun addressGenerationFailureNeverRequestsASwapQuote() =
        runBlocking {
            val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
            coEvery { accountDataSource.requestNextShieldedAddress(requireFresh = true) } throws
                FreshShieldedAddressUnavailableException()
            instance.exactInput()
            instance.exactOutput()
            instance.flex()
            verify(exactly = 0) {
                swapRepository.requestExactInputQuote(any(), any(), any(), any(), any(), any())
                swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any(), any())
                swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
            }
            verify(exactly = 3) { navigateToError(any(), any()) }
        }

    @Test
    fun rejectedCompositionCannotReplaceTheCancellationConfirmation() = runBlocking {
        val invalid = object : SwapQuote by swapQuote(zec, btc) {
            override val provider: String = "unsupported"
        }
        useCase(invalid).requestExactInput(
            amount = BigDecimal.ONE,
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = btc,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { false }
        )

        verify(exactly = 0) { swapRepository.clearQuote() }
        verify(exactly = 0) { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
        coVerify(exactly = 0) {
            zashiProposalRepository.preparePayment(exactInputDraft(), any())
        }
    }

    // region helpers

    @Test
    fun invalidRecipientsStopEveryModeBeforeFreshAddressOrProvider() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        instance.requestExactOutput(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        instance.requestFlexInputIntoZec(BigDecimal.ONE, "invalid private value", btc, BigDecimal.ONE, { true })
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any()) }
        verify(exactly = 0) {
            swapRepository.requestExactInputQuote(any(), any(), any(), any(), any(), any())
            swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any(), any())
            swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
        }
        verify(exactly = 3) {
            navigateToError(
                match<ErrorArgs.General> { it.exception.message == "Invalid swap recipient for selected asset" }, any()
            )
        }
    }

    @Test
    fun contactNetworkMismatchStopsBeforeFreshAddress() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(
            BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", btc, BigDecimal.ONE, { true },
            contactNetwork = "eth"
        )
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any()) }
        verify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any(), any()) }
        assertNavigatedToError()
    }

    @Test
    fun bitcoinPaymentRequestUsesEditedOutputAmountAndNormalizedRecipient() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_OUTPUT, TestException()))
        instance.requestExactOutput(
            BigDecimal("0.75"), "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT?amount=0.5", btc, BigDecimal.ONE, { true }
        )
        verify {
            swapRepository.requestExactOutputQuote(
                BigDecimal("0.75"), "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "deposit", btc, BigDecimal.ONE, any()
            )
        }
    }

    @Test
    fun bitcoinRequiredFieldAndIncompatibleAmountModesStopBeforeProvider() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_OUTPUT, TestException()))
        val request = "bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT?amount=0.5"
        instance.requestExactOutput(BigDecimal.ONE, "$request&req-unsupported=1", btc, BigDecimal.ONE, { true })
        instance.requestExactInput(BigDecimal.ONE, request, btc, BigDecimal.ONE, { true })
        instance.requestFlexInputIntoZec(BigDecimal.ONE, request, btc, BigDecimal.ONE, { true })
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any()) }
        verify(exactly = 0) {
            swapRepository.requestExactOutputQuote(any(), any(), any(), any(), any(), any())
            swapRepository.requestExactInputQuote(any(), any(), any(), any(), any(), any())
            swapRepository.requestFlexInputIntoZec(any(), any(), any(), any(), any(), any())
        }
    }

    @Test
    fun paymentUriIsNormalizedBeforeQuoteRequest() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        instance.requestExactInput(
            BigDecimal.ONE, " bitcoin:1BoatSLRHtKNngkdXEeobR76b53LETtpyT ", btc, BigDecimal.ONE, { true }
        )
        verify {
            swapRepository.requestExactInputQuote(
                BigDecimal.ONE, "1BoatSLRHtKNngkdXEeobR76b53LETtpyT", "deposit", btc, BigDecimal.ONE, any()
            )
        }
    }

    @Test
    fun proposalCancellationPropagatesWithoutErrorNavigation() = runBlocking {
        coEvery {
            zashiProposalRepository.preparePayment(exactInputDraft(), any())
        } throws CancellationException()
        val instance = useCase(swapQuote(zec, btc))
        assertFailsWith<CancellationException> { instance.exactInput() }
        verify(exactly = 0) { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    @Test
    fun invalidZcashSdkRecipientStopsBeforeFreshAddressOrQuote() = runBlocking {
        val instance = useCase(SwapQuoteData.Error(SwapMode.EXACT_INPUT, TestException()))
        coEvery { synchronizer.validateAddress(any()) } returns AddressType.Invalid("private native reason")
        val recipient =
            "u1l8xunezsvhq8fgzfl7404m450nwnd76zshscn6nfys7vyz2ywyh4cc5daaq0c7q2su5lqfh23sp7fkf3kt27ve" +
                "5948mzpfdvckzaect2jtte308mkwlycj2u0eac077wu70vqcetkxf"
        instance.requestExactInput(BigDecimal.ONE, recipient, zec, BigDecimal.ONE, { true })
        coVerify(exactly = 1) { synchronizer.validateAddress(recipient) }
        coVerify(exactly = 0) { accountDataSource.requestNextShieldedAddress(any()) }
        verify(exactly = 0) { swapRepository.requestExactInputQuote(any(), any(), any(), any(), any(), any()) }
        assertNavigatedToError()
    }

    private fun mismatchError(
        mode: SwapMode,
        type: SwapQuoteMismatchType,
        origin: SwapAsset = zec,
        destination: SwapAsset = btc
    ) = SwapQuoteData.Error(
        mode = mode,
        exception =
            SwapQuoteMismatchException.Reported(
                type = type,
                message = "mismatch",
                depositAddress = "deposit-address",
                provider = "near",
                originAsset = origin,
                destinationAsset = destination
            )
    )

    private fun assertForwardedToQuote() {
        verify { navigationRouter.forward(SwapQuoteArgs) }
        verify(exactly = 0) { navigateToError(any(), any()) }
    }

    private fun assertNavigatedToError() {
        verify { navigateToError(any(), any()) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    private fun assertNavigatedToInsufficientFunds() {
        verify { navigationRouter.forward(InsufficientFundsArgs) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    private fun assertNavigatedToTexUnsupported(isLedger: Boolean = false) {
        verify { navigationRouter.forward(TEXUnsupportedArgs(isLedger = isLedger)) }
        verify(exactly = 0) { navigationRouter.forward(SwapQuoteArgs) }
    }

    private fun MockKMatcherScope.exactInputDraft() =
        match<PaymentDraft> { it is PaymentDraft.Swap && it.quote.mode == SwapMode.EXACT_INPUT }

    private fun MockKMatcherScope.exactOutputDraft() =
        match<PaymentDraft> { it is PaymentDraft.Swap && it.quote.mode == SwapMode.EXACT_OUTPUT }

    private fun zodl(): WalletAccount = mockk<ZodlAccount> { every { isSpendable } returns true }

    private fun keystone(): WalletAccount = mockk<KeystoneAccount> { every { isSpendable } returns true }

    private fun ledger(): WalletAccount = mockk<LedgerAccount> { every { isSpendable } returns true }

    private suspend fun RequestSwapQuoteUseCase.exactInput(selectedAsset: SwapAsset = btc) =
        requestExactInput(
            amount = BigDecimal("1"),
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { true }
        )

    private suspend fun RequestSwapQuoteUseCase.exactOutput(selectedAsset: SwapAsset = btc) =
        requestExactOutput(
            amount = BigDecimal("1"),
            address = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { true }
        )

    private suspend fun RequestSwapQuoteUseCase.flex(selectedAsset: SwapAsset = btc, visible: Boolean = true) =
        requestFlexInputIntoZec(
            amount = BigDecimal("1"),
            refundAddress = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
            selectedAsset = selectedAsset,
            slippage = BigDecimal("2"),
            canNavigateToSwapQuote = { visible }
        )

    private suspend fun useCase(
        swapQuote: SwapQuote,
        selectedAccount: WalletAccount = zodl()
    ): RequestSwapQuoteUseCase = useCase(SwapQuoteData.Success(swapQuote), selectedAccount)

    private suspend fun useCase(
        quoteData: SwapQuoteData,
        selectedAccount: WalletAccount = zodl()
    ): RequestSwapQuoteUseCase {
        val publication = MutableStateFlow(quoteData)
        every { swapRepository.quote } returns publication
        every { swapRepository.markReviewReady(refEq(quoteData)) } answers { publication.value === quoteData }
        every { swapRepository.consumeReview(refEq(quoteData)) } answers {
            publication.value.takeIf { it === quoteData }
        }
        every { swapRepository.clearIfCurrent(any()) } answers { publication.value === firstArg<SwapQuoteData>() }
        every { swapRepository.assets } returns
            MutableStateFlow(SwapAssetsData(data = listOf(btc), zecAsset = zec))

        val shieldedAddress = "deposit"
        coEvery { synchronizer.validateAddress(any()) } returns AddressType.Unified
        coEvery { synchronizer.isTPQAddress(any()) } returns false
        val synchronizerProvider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns this@RequestSwapQuoteUseCaseTest.synchronizer
        }
        coEvery { accountDataSource.requestNextShieldedAddress(requireFresh = true) } returns shieldedAddress
        coEvery { accountDataSource.getSelectedAccount() } returns selectedAccount
        coEvery { accountDataSource.confirmSelection(selectedAccount) } returns ConfirmedAccountSelection { true }
        val access = AppAccessSession().apply { unlock() }
        val reviews = ReviewedPaymentStore(accountDataSource, access, WalletWriteAccess())
        val review = PreparePaymentReviewUseCase(
            navigationRouter, zashiProposalRepository, keystoneProposalRepository, ledgerProposalPipeline, reviews
        )
        return RequestSwapQuoteUseCase(
            navigationRouter = navigationRouter,
            navigateToErrorUseCase = navigateToError,
            swapRepository = swapRepository,
            zashiProposalRepository = zashiProposalRepository,
            keystoneProposalRepository = keystoneProposalRepository,
            ledgerProposalPipeline = ledgerProposalPipeline,
            accountDataSource = accountDataSource,
            synchronizerProvider = synchronizerProvider,
            review = review,
        )
    }

    /** A valid exact-input quote (ZEC -> btc) unless overridden to trip a specific check. */
    @Suppress("LongParameterList")
    private fun swapQuote(
        originAsset: SwapAsset,
        destinationAsset: SwapAsset,
        amountInFormatted: BigDecimal = BigDecimal("1"),
        amountOutFormatted: BigDecimal = BigDecimal("1"),
        amountIn: BigDecimal = BigDecimal("100000000"),
        mode: SwapMode = SwapMode.EXACT_INPUT,
        depositAddress: String = "deposit",
        destinationAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        refundAddress: String = "deposit"
    ): SwapQuote =
        // A hand-written fake, not a mock: mockk hangs when a stubbed member returns a @JvmInline
        // value class, and every SwapAddress implementation (DynamicSwapAddress, ...) is one.
        FakeSwapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            mode = mode,
            amountIn = amountIn,
            amountInFormatted = amountInFormatted,
            amountOutFormatted = amountOutFormatted,
            depositAddress = depositAddress,
            destinationAddress = destinationAddress,
            refundAddress = refundAddress
        )

    /** A valid exact-output quote (ZEC -> btc, EXACT_OUTPUT mode). */
    private fun exactOutputQuote(
        originAsset: SwapAsset = zec,
        destinationAsset: SwapAsset = btc,
        amountOutFormatted: BigDecimal = BigDecimal("1"),
        amountIn: BigDecimal = BigDecimal("100000000"),
        destinationAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        refundAddress: String = "deposit"
    ): SwapQuote =
        swapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            amountOutFormatted = amountOutFormatted,
            amountIn = amountIn,
            mode = SwapMode.EXACT_OUTPUT,
            destinationAddress = destinationAddress,
            refundAddress = refundAddress
        )

    /** A valid flex-input quote (btc -> ZEC): selected asset is the origin, ZEC is the destination. */
    private fun flexQuote(
        originAsset: SwapAsset = btc,
        destinationAsset: SwapAsset = zec,
        amountInFormatted: BigDecimal = BigDecimal("1"),
        refundAddress: String = "1BoatSLRHtKNngkdXEeobR76b53LETtpyT",
        destinationAddress: String = "deposit"
    ): SwapQuote =
        swapQuote(
            originAsset = originAsset,
            destinationAsset = destinationAsset,
            amountInFormatted = amountInFormatted,
            mode = SwapMode.FLEX_INPUT,
            refundAddress = refundAddress,
            destinationAddress = destinationAddress
        )

    private class TestException : Exception()

    // endregion
}
