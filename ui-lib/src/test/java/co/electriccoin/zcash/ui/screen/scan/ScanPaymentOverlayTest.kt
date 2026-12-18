package co.electriccoin.zcash.ui.screen.scan

import androidx.navigation.NavBackStackEntry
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
    fun recipientOnlyZipRetriesAfterRefusedBack() = runTest(dispatcher) {
        val drafts = mockk<co.electriccoin.zcash.ui.common.usecase.PrefillSendUseCase>(relaxed = true)
        val handler = OnZip321ScannedUseCase(mockk(), navigation, drafts, NavigateToErrorUseCase(navigation))
        val args = ScanArgs(ScanFlow.SEND, isScanZip321Enabled = false, sendEntryId = "send")
        val payment = Zip321ParseUriValidation.Valid(
            PAYMENT,
            mockk { every { payments } returns listOf(mockk { every { recipientAddress.value } returns "sample" }) }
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
        io.mockk.verify(exactly = 1) { drafts.request("send", null, any()) }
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
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(PAYMENT) } returns Zip321ParseUriValidation.Valid(
                PAYMENT,
                mockk { every { payments } returns listOf(mockk()) },
            )
        }
        val review = mockk<PreparePaymentReviewUseCase> {
            coEvery { open(any(), any(), any()) } throws failure
        }
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.HOMEPAGE), mockk(), parser, mockk(),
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
