package co.electriccoin.zcash.ui.screen.scan

import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.common.usecase.PrefillSendData
import co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionArgs
import kotlinx.coroutines.flow.first
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.InsufficientFundsException
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.redeemgift.navigateToRedeemGiftCard
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.TransactionProposalNotCreatedException
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.async
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class ScanPaymentOverlayTest {
    private val dispatcher = StandardTestDispatcher()
    private val original = ScreenVisit()
    private val account = mockk<ZodlAccount>()
    private val scannerEntry = mockk<NavBackStackEntry> { every { id } returns SCANNER }
    private val command = slot<(NavBackStackEntry?) -> NavigationCommand?>()
    private val navigation = mockk<NavigationRouter> { every { custom(capture(command)) } answers { } }

    @BeforeTest
    fun prepare() = Dispatchers.setMain(dispatcher)

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    private fun paymentParser() = mockk<Zip321ParseUriValidationUseCase> {
        coEvery { this@mockk.invoke(PAYMENT) } returns Zip321ParseUriValidation.Valid(
            PAYMENT,
            mockk {
                every { payments } returns listOf(mockk {
                    every { recipientAddress.value } returns "recipient"
                    every { nonNegativeAmount } returns null
                    every { memo?.data } returns "coffee".encodeToByteArray()
                })
            },
        )
    }

    @Test
    fun pastedLinkOpensTheBoundReviewAndPrefillsTheOriginalSendFormOnce() = runTest(dispatcher) {
        val owner = EditAccountFixtures.zodl()
        val accounts = mockk<AccountDataSource> {
            coEvery { confirmSelection(owner) } returns ConfirmedAccountSelection { true }
            every { allAccounts } returns MutableStateFlow(listOf(owner))
            every { selectionRevision } returns 1L
        }
        val access = AppAccessSession().apply { unlock() }
        val wallet = WalletWriteAccess()
        val store = ReviewedPaymentStore(accounts, access, wallet)
        val drafts = PrefillSendUseCase(accounts, access, wallet)
        val proposal = Zip321TransactionProposal(
            mockk { every { address } returns "recipient" }, Zatoshi(57L), Memo("coffee"), mockk()
        )
        val software = mockk<ZashiProposalRepository> {
            every { transactionProposal } returns MutableStateFlow<TransactionProposal?>(proposal)
            coEvery { preparePayment(PaymentDraft.Zip321(PAYMENT), any()) } returns proposal
        }
        val review = PreparePaymentReviewUseCase(navigation, software, mockk(), mockk(), store)
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.SEND, sendEntryId = "send"), mockk(), paymentParser(), mockk(),
            OnZip321ScannedUseCase(review, navigation, drafts, NavigateToErrorUseCase(navigation)),
            navigateToRedeemGiftCard(GiftCardLinkStoreImpl(), navigation),
        )
        val from = PaymentReviewOrigin(SCANNER, owner, original::isCurrent)
        scanner.pastePayment(from, original, { PAYMENT }) { error("valid request") }
        runCurrent()
        assertNull(store.current.value)
        val delivery = assertIs<NavigationCommand.Replace>(pendingDelivery().resolve(scannerEntry))
        runCurrent()
        original.end()
        val reviewed = requireNotNull(store.current.value)
        assertEquals(reviewed.id, assertIs<ReviewTransactionArgs>(delivery.routes.single()).reviewId)
        kotlin.test.assertSame(proposal, reviewed.proposal)
        kotlin.test.assertSame(owner, reviewed.owner.account)
        assertEquals(true, store.permits(reviewed))
        val draft = drafts.observe("send", null).first()
        assertEquals(PrefillSendData.All(Zatoshi(57L), "recipient", null, listOf("coffee")), draft.data)
        assertEquals(true, draft.consume())
        assertEquals(false, draft.consume())
    }

    @Test
    fun pasteAcceptsAnAddressOnlyLinkWithoutDroppingOtherRequestFields() = runTest(dispatcher) {
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(any()) } returns Zip321ParseUriValidation.SingleAddress("recipient")
        }
        val type = cash.z.ecc.android.sdk.type.AddressType.Unified
        val engine = mockk<cash.z.ecc.android.sdk.Synchronizer> {
            coEvery { validateAddress("recipient") } returns type
        }
        val from = origin(original)
        val args = ScanArgs(ScanFlow.SEND, true, "send")
        val drafts = mockk<PrefillSendUseCase>(relaxed = true)
        val address = co.electriccoin.zcash.ui.common.usecase.OnAddressScannedUseCase(navigation, drafts, mockk())
        val scanner = ScanZashiAddressVM(
            args, mockk { coEvery { getSynchronizer() } returns engine }, parser, address, mockk(), mockk(),
        )
        var invalid = 0
        suspend fun paste(link: String) {
            scanner.pastePayment(from, original, { link }) { invalid++ }.join()
        }
        paste("zcash:recipient?amount=1")
        paste("zcash:recipient?memo=YWJj")
        paste("zcash:other")
        assertEquals(3, invalid)
        assertEquals(false, command.isCaptured)
        val first = scanner.pastePayment(from, original, { "zcash:recipient" }) { invalid++ }
        runCurrent()
        val expired = pendingDelivery()
        first.join()
        assertEquals(ScanValidationState.UNAVAILABLE, scanner.state.value)
        assertNull(expired.resolve(scannerEntry))
        val retry = scanner.pastePayment(from, original, { "zcash:recipient" }) { invalid++ }
        runCurrent()
        assertIs<NavigationCommand.Back>(pendingDelivery().resolve(scannerEntry))
        retry.join()
        paste("zcash:recipient")
        assertEquals(3, invalid)
        assertEquals(ScanValidationState.VALID, scanner.state.value)
        io.mockk.verify(exactly = 1) { drafts.request("send", null, PrefillSendData.FromAddressScan("recipient")) }
    }

    @Test
    fun leavingScannerReleasesSuspendedChecksForTheNextVisit() = runTest(dispatcher) {
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(PAYMENT) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        }
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.SEND, true, "send"), mockk(), parser, mockk(), mockk(),
            navigateToRedeemGiftCard(GiftCardLinkStoreImpl(), navigation),
        )
        val paste = scanner.pastePayment(origin(original), original, { PAYMENT }) { error("Cancelled") }
        runCurrent()
        val queued = scanner.onScanned(PAYMENT, origin(original), original)
        runCurrent()
        original.end()
        runCurrent()
        assertEquals(true, paste.isCancelled)
        assertEquals(true, queued.isCancelled)
        val gallery = ScreenVisit()
        val image = scanner.onImageScanned(ImageToQrCodeResult.SingleCode(PAYMENT), origin(gallery), gallery)
        runCurrent()
        gallery.end()
        runCurrent()
        assertEquals(true, image.isCancelled)
        val next = ScreenVisit()
        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(next), next)
        runCurrent()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
    }

    @Test
    fun interruptedCameraAndPasteChecksAllowAnImmediateRetry() = runTest(dispatcher) {
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(PAYMENT) } throws kotlinx.coroutines.CancellationException()
        }
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.SEND, true, "send"), mockk(), parser, mockk(), mockk(),
            navigateToRedeemGiftCard(GiftCardLinkStoreImpl(), navigation),
        )
        scanner.onScanned(PAYMENT, origin(original), original).join()
        assertEquals(ScanValidationState.UNAVAILABLE, scanner.state.value)
        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(original), original).join()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
        scanner.pastePayment(origin(original), original, { PAYMENT }) { error("Not a clipboard failure") }.join()
        assertEquals(ScanValidationState.UNAVAILABLE, scanner.state.value)
    }

    @Test
    fun pasteRequiresAnActivePaymentRouteAndPreservesTheSameReview() = runTest(dispatcher) {
        assertEquals(false, ScanArgs(ScanFlow.ADDRESS_BOOK).acceptsPaymentLink)
        assertEquals(false, ScanArgs(ScanFlow.SEND, false, "send").acceptsPaymentLink)
        assertEquals(false, ScanArgs(ScanFlow.SEND).acceptsPaymentLink)
        assertEquals(true, ScanArgs(ScanFlow.SEND, true, "send").acceptsPaymentLink)
        val scanner = scannerShowingWrongImage(TexUnsupportedOnKSException())
        var reads = 0
        var invalid = 0
        fun paste(text: String?) = scanner.pastePayment(
            origin(original), original,
            readLink = {
                reads++
                text
            },
            onInvalid = { invalid++ },
        )

        paste(null)
        runCurrent()
        assertEquals(1, invalid)
        paste(PAYMENT)
        paste(PAYMENT)
        runCurrent()
        assertEquals(2, reads)
        assertEquals(
            NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = false))),
            pendingDelivery().resolve(scannerEntry)
        )
        runCurrent()
        assertEquals(ScanValidationState.VALID, scanner.state.value)
        original.end()
        paste(PAYMENT)
        runCurrent()
        assertEquals(2, reads)
    }

    @Test
    fun refusedOverlayKeepsPreviousFeedbackWhenTheScannerReturns() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage(TexUnsupportedOnKSException())
        scanner.onScanned(PAYMENT, origin(original), original)
        runCurrent()

        val pending = pendingDelivery()
        original.end()
        assertNull(pending.resolve(mockk { every { id } returns "unrelated" }))
        scanner.onVisit(ScreenVisit())
        advanceUntilIdle()

        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
    }

    @Test
    fun acknowledgedOverlayClearsOnReturnAndAcceptsFreshGalleryInput() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage(TexUnsupportedOnKSException())
        scanner.onScanned(PAYMENT, origin(original), original)
        runCurrent()
        assertEquals(
            NavigationCommand.Forward(listOf(TEXUnsupportedArgs(isLedger = false))),
            pendingDelivery().resolve(scannerEntry),
        )
        runCurrent()
        scanner.onVisit(original)
        runCurrent()
        assertEquals(ScanValidationState.VALID, scanner.state.value)

        original.end()
        val resumed = ScreenVisit()
        scanner.onVisit(resumed)
        runCurrent()
        assertEquals(ScanValidationState.NONE, scanner.state.value)

        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(original), original)
        runCurrent()
        assertEquals(ScanValidationState.NONE, scanner.state.value)
        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(resumed), resumed)
        runCurrent()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
    }

    @Test
    fun acknowledgedReplacementRemainsTerminal() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage(InsufficientFundsException())
        scanner.onScanned(PAYMENT, origin(original), original)
        runCurrent()
        assertEquals(
            NavigationCommand.Replace(listOf(InsufficientFundsArgs)),
            pendingDelivery().resolve(scannerEntry),
        )
        runCurrent()

        original.end()
        val resumed = ScreenVisit()
        scanner.onVisit(resumed)
        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(resumed), resumed)
        runCurrent()
        assertEquals(ScanValidationState.VALID, scanner.state.value)
    }

    @Test
    fun selectedGalleryInputTakesPriorityOverDeferredCameraDelivery() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage(TexUnsupportedOnKSException())
        var galleryPending = false
        val canReadCamera = { !galleryPending }
        val cameraOrigin = PaymentReviewOrigin(SCANNER, account) { original.isCurrent() && canReadCamera() }
        scanner.onScanned(PAYMENT, cameraOrigin, original, canReadCamera)
        runCurrent()

        val pending = pendingDelivery()
        galleryPending = true
        assertNull(pending.resolve(scannerEntry))
        scanner.onImageScanned(ImageToQrCodeResult.MultipleCodes, origin(original), original)
        advanceUntilIdle()
        assertEquals(ScanValidationState.SEVERAL_CODES_FOUND, scanner.state.value)
    }

    @Test
    fun restoredRepeatSendReplacesTheWholeRequestOnlyAfterSuccessfulBack() = runTest(dispatcher) {
        val drafts = mockk<co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase>(relaxed = true)
        val handler = OnZip321ScannedUseCase(mockk(), navigation, drafts, NavigateToErrorUseCase(navigation))
        val args = ScanArgs(ScanFlow.SEND, isScanZip321Enabled = false, sendEntryId = "send")
        val payment = Zip321ParseUriValidation.Valid(
            PAYMENT,
            mockk {
                every { payments } returns listOf(mockk {
                    every { recipientAddress.value } returns "newRecipient"
                    every { nonNegativeAmount?.toZecValueString() } returns "1"
                    every { memo } returns null
                })
            }
        )
        val refused = backgroundScope.async { handler(payment, args, origin(original)) }
        runCurrent()
        val late = pendingDelivery()
        assertNull(late.resolve(null))
        assertEquals(OnZip321ScannedUseCase.Delivery.REFUSED, refused.await())
        assertNull(late.resolve(scannerEntry))
        io.mockk.verify(exactly = 0) { drafts.request(any(), any(), any()) }
        val retry = backgroundScope.async { handler(payment, args, origin(original)) }
        runCurrent()
        assertEquals(NavigationCommand.Back, pendingDelivery().resolve(scannerEntry))
        assertEquals(OnZip321ScannedUseCase.Delivery.SCANNER_CLOSED, retry.await())
        io.mockk.verify(exactly = 1) {
            drafts.request("send", null, PrefillSendData.All(Zatoshi(100_000_000L), "newRecipient", null, null))
        }
    }

    @Test
    fun plainAddressNeedsTheOriginalVisitAtDelivery() = runTest(dispatcher) {
        val scan = co.electriccoin.zcash.ui.common.usecase.OnAddressScannedUseCase(
            navigation, mockk(), NavigateToErrorUseCase(navigation)
        )
        val from = PaymentReviewOrigin(SCANNER, EditAccountFixtures.zodl()) { original.isCurrent() }
        val type = cash.z.ecc.android.sdk.type.AddressType.Transparent
        assertEquals(false, scan("sample", type, ScanArgs(ScanFlow.SEND), from))
        val delivered = backgroundScope.async {
            scan("sample", cash.z.ecc.android.sdk.type.AddressType.Transparent, ScanArgs(ScanFlow.HOMEPAGE), from)
        }
        runCurrent()
        val pending = pendingDelivery()
        original.end()
        assertNull(pending.resolve(scannerEntry))
        assertEquals(false, delivered.await())
    }

    @Test
    fun scannerKeepsAnUnspecifiedAmountBlankAlongsideTheMemo() = runTest(dispatcher) {
        val drafts = mockk<PrefillSendUseCase>(relaxed = true)
        val review = mockk<PreparePaymentReviewUseCase> {
            coEvery { open(any(), any(), any()) } throws TransactionProposalNotCreatedException(Exception())
        }
        val handler = OnZip321ScannedUseCase(review, navigation, drafts, NavigateToErrorUseCase(navigation))
        val args = ScanArgs(ScanFlow.SEND, isScanZip321Enabled = true, sendEntryId = "send")
        val payment = assertIs<Zip321ParseUriValidation.Valid>(paymentParser()(PAYMENT))
        val result = backgroundScope.async { handler(payment, args, origin(original)) }
        runCurrent()
        assertEquals(NavigationCommand.Back, pendingDelivery().resolve(scannerEntry))
        assertEquals(OnZip321ScannedUseCase.Delivery.SCANNER_CLOSED, result.await())
        io.mockk.verify(exactly = 1) {
            drafts.request("send", null, PrefillSendData.All(null, "recipient", null, listOf("coffee")))
        }
    }

    @Test
    fun accountChangeRejectsQueuedEditableFallback() = runTest(dispatcher) {
        val owner = EditAccountFixtures.zodl()
        var revision = 1L
        val accounts = mockk<AccountDataSource> {
            every { selectionRevision } answers { revision }
            every { allAccounts } returns MutableStateFlow(listOf(owner))
        }
        val current = accounts.scanOwner(owner, WalletWriteAccess())
        val scanner = scannerShowingWrongImage(TransactionProposalNotCreatedException(Exception()))
        scanner.onScanned(PAYMENT, PaymentReviewOrigin(SCANNER, owner, current), original)
        runCurrent()
        val pending = pendingDelivery()
        revision++
        assertNull(pending.resolve(scannerEntry))
        advanceUntilIdle()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
    }

    private fun TestScope.scannerShowingWrongImage(failure: Exception): ScanZashiAddressVM {
        val review = mockk<PreparePaymentReviewUseCase> {
            coEvery { open(any(), any(), any()) } throws failure
        }
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.HOMEPAGE), mockk(), paymentParser(), mockk(),
            OnZip321ScannedUseCase(review, navigation, mockk(), NavigateToErrorUseCase(navigation)),
            navigateToRedeemGiftCard(GiftCardLinkStoreImpl(), navigation),
        )
        scanner.onImageScanned(ImageToQrCodeResult.NoCode, origin(original), original)
        runCurrent()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
        return scanner
    }

    private fun origin(visit: ScreenVisit) = PaymentReviewOrigin(SCANNER, account, visit::isCurrent)

    private fun pendingDelivery() = assertIs<NavigationCommand.FromEntry>(command.captured(scannerEntry))

    private companion object {
        const val SCANNER = "scanner"
        const val PAYMENT = "synthetic-payment-request"
    }
}
