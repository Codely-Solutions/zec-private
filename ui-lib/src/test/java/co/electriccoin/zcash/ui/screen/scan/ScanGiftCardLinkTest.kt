package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.model.AppAccessSession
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
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.StateFlow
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class AddressScannerFixture(
    val owner: ScannerInputOwner,
    val state: StateFlow<ScanValidationState>,
    val scan: (String, () -> Boolean) -> Job,
    val image: (ImageToQrCodeResult, () -> Boolean) -> Job,
)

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
                    navigationRouter = router,
                    appAccess = AppAccessSession().apply { unlock() },
                )

            vm.onScanned(" $LINK\n")
            advanceUntilIdle()

            assertEquals(ScanValidationState.VALID, vm.state.value)
            val args = assertIs<RedeemGiftArgs>(router.replacedRoutes.single())
            assertEquals(LINK, store.take(args.linkId))
            confirmVerified(zip321Parser, synchronizerProvider, onAddressScanned, onZip321Scanned)
        }

    @Test
    fun theZashiScannerDiscardsAParsedAddressAfterInputOwnershipExpires() =
        runTest(dispatcher) {
            val source = "synthetic-payment-uri"
            val parse = CompletableDeferred<Zip321ParseUriValidationUseCase.Zip321ParseUriValidation>()
            coEvery { zip321Parser(source) } coAnswers { parse.await() }
            val synchronizerProvider = mockk<SynchronizerProvider>()
            val onAddress = mockk<OnAddressScannedUseCase>()
            val onZip321 = mockk<OnZip321ScannedUseCase>()
            val vm = ScanZashiAddressVM(
                args = ScanArgs(flow = ScanFlow.HOMEPAGE),
                synchronizerProvider = synchronizerProvider,
                zip321ParseUriValidationUseCase = zip321Parser,
                onAddressScanned = onAddress,
                zip321Scanned = onZip321,
                navigateToRedeemGiftCard = navigateToRedeemGiftCard,
                navigationRouter = router,
                appAccess = AppAccessSession().apply { unlock() },
            )
            var canDeliver = true
            vm.onImageScanned(ImageToQrCodeResult.SingleCode(source)) { canDeliver }
            runCurrent()
            canDeliver = false
            parse.complete(Zip321ParseUriValidationUseCase.Zip321ParseUriValidation.SingleAddress("synthetic"))
            runCurrent()

            assertEquals(ScanValidationState.NONE, vm.state.value)
            assertTrue(router.replacedRoutes.isEmpty())
            confirmVerified(synchronizerProvider, onAddress, onZip321)
        }

    @Test
    fun galleryFeedbackSupersedesAddressCameraWorkWaitingForAnEngine() = runTest(dispatcher) {
        for (generic in listOf(false, true)) {
            val entry = ActiveNavigationEntry("address-scan", null)
            router.activeEntry.value = entry
            val access = AppAccessSession().apply { unlock() }
            val waitingForEngine = CompletableDeferred<Unit>()
            val engine = mockk<SynchronizerProvider> {
                coEvery { getSynchronizer() } coAnswers {
                    waitingForEngine.complete(Unit)
                    awaitCancellation()
                }
            }
            val parser = Zip321ParseUriValidationUseCase(engine)
            val scanner = if (generic) {
                val vm = ScanGenericAddressVM(
                    ScanGenericAddressArgs(), parser, NavigateToScanGenericAddressUseCase(router, access),
                    navigateToRedeemGiftCard, router, access, entry.id,
                )
                AddressScannerFixture(assertNotNull(vm.inputOwner), vm.state, vm::onScanned, vm::onImageScanned)
            } else {
                val vm = ScanZashiAddressVM(
                    ScanArgs(flow = ScanFlow.HOMEPAGE), engine, parser, mockk(), mockk(),
                    navigateToRedeemGiftCard, router, access, entry.id,
                )
                AddressScannerFixture(assertNotNull(vm.inputOwner), vm.state, vm::onScanned, vm::onImageScanned)
            }
            val canScan = scanner.owner.awaitCameraDelivery()
            val camera = assertNotNull(scanner.owner.deliverCameraScan(canScan) { scanner.scan("synthetic", it) })
            waitingForEngine.await()
            assertTrue(scanner.owner.beginGalleryRequest())
            val image = assertNotNull(scanner.owner.takeGalleryRequest())
            val canDeliver = assertNotNull(image.awaitResultDelivery())
            val gallery = scanner.image(ImageToQrCodeResult.NoCode, canDeliver)
            runCurrent()

            assertTrue(camera.isCancelled)
            assertTrue(gallery.isCompleted)
            assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
            assertNull(scanner.owner.deliverCameraScan(canScan) { error("The gallery still owns input") })
            scanner.owner.finishGalleryRequest(image)
            assertTrue(canScan())
        }
    }

    @Test
    fun theGenericScannerKeepsValidationWhenAQueuedGiftResultIsRefused() =
        runTest(dispatcher) {
            val entryId = "generic-scan"
            router.activeEntry.value = ActiveNavigationEntry(entryId, null)
            val vm = ScanGenericAddressVM(
                args = ScanGenericAddressArgs(),
                parseZip321 = zip321Parser,
                navigateToScanAddress = NavigateToScanGenericAddressUseCase(router, AppAccessSession()),
                navigateToRedeemGiftCard = navigateToRedeemGiftCard,
                navigationRouter = router,
                appAccess = AppAccessSession().apply { unlock() },
                sourceEntryId = entryId,
            )
            vm.onImageScanned(ImageToQrCodeResult.NoCode)
            runCurrent()
            assertEquals(ScanValidationState.INVALID_IMAGE, vm.state.value)

            var permits = true
            router.deferOwnedDelivery = true
            vm.onScanned(LINK) { permits }
            runCurrent()
            permits = false
            router.deliverOwnedCommands()
            runCurrent()

            assertEquals(ScanValidationState.INVALID_IMAGE, vm.state.value)
            assertTrue(router.replacedRoutes.isEmpty())
        }

    @Test
    fun theGenericScannerResolvesAsCancelledAndOpensTheRedeemFlow() =
        runTest(dispatcher) {
            val navigateToScanAddress = NavigateToScanGenericAddressUseCase(router, AppAccessSession())
            val scan = async { navigateToScanAddress() }
            runCurrent()
            val scanArgs = assertIs<ScanGenericAddressArgs>(router.forwardedRoutes.single())
            val vm =
                ScanGenericAddressVM(
                    args = scanArgs,
                    parseZip321 = zip321Parser,
                    navigateToScanAddress = navigateToScanAddress,
                    navigateToRedeemGiftCard = navigateToRedeemGiftCard,
                    navigationRouter = router,
                    appAccess = AppAccessSession().apply { unlock() },
                )

            vm.onScanned(LINK)
            advanceUntilIdle()

            assertNull(scan.await())
            assertEquals(ScanValidationState.VALID, vm.state.value)
            val args = assertIs<RedeemGiftArgs>(router.replacedRoutes.single())
            assertEquals(LINK, store.take(args.linkId))
            assertEquals(0, router.backCount)
            confirmVerified(zip321Parser)
        }

    private companion object {
        const val LINK = "https://gift.zodl.com/#v=1&key=zgift1test&height=3100000"
    }
}
