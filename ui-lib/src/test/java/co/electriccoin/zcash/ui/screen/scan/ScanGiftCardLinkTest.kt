package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.usecase.NavigateToScanGenericAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.OnAddressScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.screen.redeemgift.RecordingNavigationRouter
import co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftArgs
import co.electriccoin.zcash.ui.screen.redeemgift.navigateToRedeemGiftCard
import io.mockk.coEvery
import io.mockk.confirmVerified
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.usecase.PickerVisit
import co.electriccoin.zcash.ui.screen.redeemgift.GiftGallery
import co.electriccoin.zcash.ui.screen.redeemgift.GiftScreenOrigin
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

/**
 * The address scanners hand a scanned gift card link to the redeem flow by id only: the link never reaches the
 * ZIP-321 or address parsers, nor the caller as an address.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanGiftCardLinkTest {
    private lateinit var dispatcher: TestDispatcher

    private val store = GiftCardLinkStoreImpl()

    private val router = RecordingNavigationRouter()

    private val navigateToRedeemGiftCard = navigateToRedeemGiftCard(store, router)

    private val zip321Parser = mockk<Zip321ParseUriValidationUseCase>()

    @BeforeTest
    fun setUp() {
        dispatcher = StandardTestDispatcher()
        Dispatchers.setMain(dispatcher)
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun theZashiScannerOpensTheRedeemFlowWithoutParsingTheLink() =
        runTest(dispatcher) {
            val synchronizerProvider = mockk<SynchronizerProvider>()
            val onAddressScanned = mockk<OnAddressScannedUseCase>()
            val onZip321Scanned = mockk<OnZip321ScannedUseCase>()
            val vm =
                ScanZashiAddressVM(
                    args = ScanArgs(flow = ScanFlow.HOMEPAGE),
                    synchronizerProvider = synchronizerProvider,
                    zip321ParseUriValidationUseCase = zip321Parser,
                    onAddressScanned = onAddressScanned,
                    zip321Scanned = onZip321Scanned,
                    navigateToRedeemGiftCard = navigateToRedeemGiftCard,
                )

            val visit = ScreenVisit()
            val gift = GiftScreenOrigin(router.entryId) { true }
            router.deferDelivery = true
            vm.onScanned(LINK, visit = visit, gift = gift)
            runCurrent()
            visit.end()
            router.deliver()
            advanceUntilIdle()
            assertTrue(router.replacedRoutes.isEmpty())
            assertEquals(ScanValidationState.NONE, vm.state.value)

            val resumed = ScreenVisit()
            vm.onScanned(LINK, visit = resumed, gift = gift)
            advanceUntilIdle()
            router.deliver()
            assertTrue(router.replacedRoutes.isEmpty())
            assertEquals(ScanValidationState.NONE, vm.state.value)

            router.deferDelivery = false
            vm.onScanned(" $LINK\n", visit = resumed, gift = gift)
            advanceUntilIdle()

            assertEquals(ScanValidationState.VALID, vm.state.value)
            val args = assertIs<RedeemGiftArgs>(router.replacedRoutes.single())
            assertEquals(LINK, store.take(args.linkId))
            confirmVerified(zip321Parser, synchronizerProvider, onAddressScanned, onZip321Scanned)
        }

    @Test
    fun theGenericScannerResolvesAsCancelledAndOpensTheRedeemFlow() =
        runTest(dispatcher) {
            val navigateToScanAddress = NavigateToScanGenericAddressUseCase(router)
            val scan = async { navigateToScanAddress() }
            runCurrent()
            val scanArgs = assertIs<ScanGenericAddressArgs>(router.forwardedRoutes.single())
            navigateToScanAddress.requests.attach(scanArgs.requestId) { next ->
                router.replace(requireNotNull(next).invoke())
                true
            }
            val vm =
                ScanGenericAddressVM(
                    args = scanArgs,
                    parseZip321 = zip321Parser,
                    navigateToScanAddress = navigateToScanAddress,
                    navigateToRedeemGiftCard = navigateToRedeemGiftCard,
                )

            vm.onScanned(LINK, co.electriccoin.zcash.ui.common.usecase.PickerVisit("scan") { false })
            runCurrent()
            kotlin.test.assertTrue(scan.isActive && router.replacedRoutes.isEmpty())
            vm.onScanned(LINK, co.electriccoin.zcash.ui.common.usecase.PickerVisit("scan") { true })
            advanceUntilIdle()

            assertNull(scan.await())
            assertEquals(ScanValidationState.VALID, vm.state.value)
            val args = assertIs<RedeemGiftArgs>(router.replacedRoutes.single())
            assertEquals(LINK, store.take(args.linkId))
            assertEquals(0, router.backCount)
            confirmVerified(zip321Parser)
        }

    @Test
    fun leavingAStalledContactScanReleasesCameraAndImageChecks() = runTest(dispatcher) {
        val addresses = NavigateToScanGenericAddressUseCase(router)
        val scan = async { addresses() }
        runCurrent()
        val args = assertIs<ScanGenericAddressArgs>(router.forwardedRoutes.single())
        addresses.requests.attach(args.requestId) { true }
        val vm = ScanGenericAddressVM(args, zip321Parser, addresses, navigateToRedeemGiftCard)
        val access = AppAccessSession().apply { unlock() }
        coEvery { zip321Parser("stalled") } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val camera = ScreenVisit()
        val previous = vm.onScanned("stalled", PickerVisit("scanner", camera, camera::isCurrent))
        runCurrent()
        camera.end()
        runCurrent()
        assertTrue(previous.isCancelled)
        val next = ScreenVisit()
        val gallery = GiftGallery("scanner", { true }, access, this, { next }, vm.gallery)
        val deliver = requireNotNull(gallery.begin(GiftScreenOrigin("scanner") { true }))
        deliver(ImageToQrCodeResult.SingleCode("stalled"))
        runCurrent()
        assertTrue(gallery.isPending)
        next.end()
        runCurrent()
        assertTrue(!gallery.isPending)
        coEvery { zip321Parser("fresh") } returns Zip321ParseUriValidationUseCase.Zip321ParseUriValidation.Invalid
        val fresh = ScreenVisit()
        vm.onScanned("fresh", PickerVisit("scanner", fresh, fresh::isCurrent))
        runCurrent()
        assertEquals("fresh", scan.await()?.address)
    }

    @Test
    fun chosenImageWinsOverCameraDuringDecodeAndParsingAfterRecreation() = runTest(dispatcher) {
        val useCase = NavigateToScanGenericAddressUseCase(router)
        val scan = async { useCase() }
        runCurrent()
        val args = assertIs<ScanGenericAddressArgs>(router.forwardedRoutes.single())
        useCase.requests.attach(args.requestId) { true }
        val vm = ScanGenericAddressVM(args, zip321Parser, useCase, navigateToRedeemGiftCard)
        val access = AppAccessSession().apply { unlock() }
        val entry = "scanner"
        val first = ScreenVisit()
        val original = GiftGallery(entry, { true }, access, this, { first }, vm.gallery)
        val oldCamera = PickerVisit(entry, first, original.captureCameraDelivery())
        requireNotNull(original.begin(GiftScreenOrigin(entry) { true }))
        first.end()
        val resumed = ScreenVisit()
        val gallery = GiftGallery(entry, { true }, access, this, { resumed }, vm.gallery)
        val camera = PickerVisit(entry, resumed, gallery.captureCameraDelivery())
        val parsed = CompletableDeferred<Unit>()
        coEvery { zip321Parser("chosen") } coAnswers {
            parsed.await()
            Zip321ParseUriValidationUseCase.Zip321ParseUriValidation.Invalid
        }
        vm.onScanned(LINK, oldCamera)
        vm.onScanned(LINK, camera)
        runCurrent()
        assertTrue(scan.isActive && router.replacedRoutes.isEmpty())
        requireNotNull(gallery.captureRestoredHandler())(ImageToQrCodeResult.SingleCode("chosen"))
        runCurrent()
        assertTrue(gallery.isPending && !camera.current())
        vm.onScanned(LINK, camera)
        parsed.complete(Unit)
        advanceUntilIdle()
        assertEquals("chosen", scan.await()?.address)
        assertTrue(!gallery.isPending && router.replacedRoutes.isEmpty())
    }

    private companion object {
        const val LINK = "https://gift.zodl.com/#v=1&key=zgift1test&height=3100000"
    }
}
