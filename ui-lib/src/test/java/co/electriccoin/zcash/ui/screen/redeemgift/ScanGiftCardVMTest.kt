package co.electriccoin.zcash.ui.screen.redeemgift

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkArgs
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import co.electriccoin.zcash.ui.screen.scan.deliverDecodedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gift card scanner only lets gift card links through, and hands them to the redeem screen by id only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanGiftCardVMTest {
    private lateinit var dispatcher: TestDispatcher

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
    fun scannedGiftLinkReplacesTheScannerWithTheRedeemScreen() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(LINK, env.origin)
            advanceUntilIdle()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(LINK, env.store.take(args.linkId))
            assertEquals(ScanValidationState.VALID, env.vm.state.value.validation)
            assertTrue(env.router.replacedRoutes.isEmpty())
        }

    /** Routes are serialized into the saved instance state, so the serialized route must not hold the link. */
    @Test
    fun routeNeverCarriesTheLink() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(LINK, env.origin)
            advanceUntilIdle()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertFalse(Json.encodeToString(RedeemGiftArgs.serializer(), args).contains(LINK_SECRET))
        }

    @Test
    fun vizorLinkIsAccepted() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(VIZOR_LINK, env.origin)
            advanceUntilIdle()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(VIZOR_LINK, env.store.take(args.linkId))
        }

    @Test
    fun otherQrCodesAreRejected() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned("zcash:u1someaddress?amount=1", env.origin)
            advanceUntilIdle()

            assertEquals(ScanValidationState.INVALID, env.vm.state.value.validation)
            assertTrue(env.router.replacedFrom.isEmpty())
        }

    @Test
    fun pasteLinkOpensThePasteScreenWithoutReadingTheClipboard() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onPaste(env.origin)
            advanceUntilIdle()

            assertEquals(listOf<Any>(PasteGiftCardLinkArgs), env.router.forwardedRoutes)
            assertTrue(env.router.replacedFrom.isEmpty())
            assertEquals(ScanValidationState.NONE, env.vm.state.value.validation)
        }

    @Test
    fun theStateCarriesTheScannersCopyAndBack() =
        runTest(dispatcher) {
            val env = Env()

            assertEquals(stringRes(R.string.redeemGift_scan_invalid), env.vm.state.value.invalidQrText)
            assertNull(env.vm.state.value.infoText)
            env.vm.onBack(env.origin)
            assertEquals(1, env.router.backCount)

            val external = Env(isFromExternalLink = true)
            assertEquals(stringRes(R.string.redeemGift_scan_externalLink), external.vm.state.value.infoText)
        }

    @Test
    fun onlyTheFirstLinkIsHandled() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(LINK, env.origin)
            env.vm.onImageScanned(ImageToQrCodeResult.SingleCode(LINK), env.origin) { true }
            advanceUntilIdle()

            assertEquals(1, env.router.redeemReplacingGiftCardScan().size)
        }

    @Test
    fun pasteIsIgnoredOnceALinkWasTaken() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(LINK, env.origin)
            advanceUntilIdle()
            env.vm.onPaste(env.origin)

            assertEquals(1, env.router.redeemReplacingGiftCardScan().size)
            assertTrue(env.router.forwardedRoutes.isEmpty())
        }

    @Test
    fun aScanErrorMarksTheScanInvalidUntilALinkWasTaken() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScannedError(env.origin)
            advanceUntilIdle()
            assertEquals(ScanValidationState.INVALID, env.vm.state.value.validation)

            env.vm.onScanned(LINK, env.origin)
            env.vm.onScannedError(env.origin)
            advanceUntilIdle()
            assertEquals(ScanValidationState.VALID, env.vm.state.value.validation)
        }

    @Test
    fun anImageWithSeveralCodesOrNoneIsReportedAsSuch() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onImageScanned(ImageToQrCodeResult.MultipleCodes, env.origin) { true }
            advanceUntilIdle()
            assertEquals(ScanValidationState.SEVERAL_CODES_FOUND, env.vm.state.value.validation)

            env.vm.onImageScanned(ImageToQrCodeResult.NoCode, env.origin) { true }
            advanceUntilIdle()
            assertEquals(ScanValidationState.INVALID_IMAGE, env.vm.state.value.validation)
            assertTrue(env.router.replacedFrom.isEmpty())
        }

    @Test
    fun anImageOfAGiftCardOpensTheRedeemScreenAndLaterImagesAreIgnored() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onImageScanned(ImageToQrCodeResult.SingleCode(" $LINK "), env.origin) { true }
            advanceUntilIdle()
            env.vm.onImageScanned(ImageToQrCodeResult.NoCode, env.origin) { true }
            advanceUntilIdle()

            val args = env.router.redeemReplacingGiftCardScan().single()
            assertEquals(LINK, env.store.take(args.linkId))
            assertEquals(ScanValidationState.VALID, env.vm.state.value.validation)
        }

    @Test
    fun scansAfterTheFirstLinkAreIgnored() =
        runTest(dispatcher) {
            val env = Env()

            env.vm.onScanned(LINK, env.origin)
            env.vm.onScanned(VIZOR_LINK, env.origin)
            env.vm.onScanned("zcash:u1someaddress", env.origin)
            advanceUntilIdle()

            assertEquals(1, env.router.redeemReplacingGiftCardScan().size)
            assertEquals(ScanValidationState.VALID, env.vm.state.value.validation)
        }

    @Test
    fun scannerNavigationUsesTheDisplayedVisitAndAccessGrantAtDelivery() =
        runTest(dispatcher) {
            val env = Env()
            val access = AppAccessSession().apply { unlock() }
            val visit = ScreenVisit()
            fun origin(displayed: ScreenVisit): GiftScreenOrigin {
                val grant = requireNotNull(access.capture())
                return GiftScreenOrigin(env.router.entryId) { displayed.isCurrent() && grant() }
            }

            env.router.deferDelivery = true
            val original = origin(visit)
            env.vm.onBack(original)
            env.vm.onPaste(original)
            env.vm.onScanned(LINK, original)
            runCurrent()
            visit.end()
            env.router.deliver()
            env.vm.onPaste(original)
            env.router.deliver()

            val returned = ScreenVisit()
            val priorGrant = origin(returned)
            env.vm.onImageScanned(ImageToQrCodeResult.SingleCode(LINK), priorGrant) { true }
            runCurrent()
            access.lock()
            access.unlock()
            env.router.deliver()
            assertEquals(0, env.router.backCount)
            assertTrue(env.router.forwardedRoutes.isEmpty())
            assertTrue(env.router.replacedFrom.isEmpty())
            assertEquals(ScanValidationState.NONE, env.vm.state.value.validation)

            env.vm.onScanned(LINK, origin(returned))
            runCurrent()
            env.router.deliver()
            assertEquals(LINK, env.store.take(env.router.redeemReplacingGiftCardScan().single().linkId))
        }

    @Test
    fun aGiftScanCannotCommitAfterNavigationDeliveryExpires() =
        runTest(dispatcher) {
            val env = Env()
            env.router.deferDelivery = true
            val pending = env.vm.onScanned(LINK, env.origin)
            runCurrent()
            assertFalse(pending.isCompleted)
            advanceTimeBy(2_001)
            assertTrue(pending.isCompleted)
            env.router.deliver()

            assertTrue(env.router.replacedFrom.isEmpty())
            assertEquals(ScanValidationState.NONE, env.vm.state.value.validation)

            env.vm.onScanned(LINK, env.origin)
            runCurrent()
            env.router.deliver()
            assertEquals(LINK, env.store.take(env.router.redeemReplacingGiftCardScan().single().linkId))
        }

    @Test
    fun aRedeliveredImageBelongsToTheSameEntryAndGrantAcrossRecreation() =
        runTest(dispatcher) {
            val env = Env()
            val access = AppAccessSession().apply { unlock() }
            val entry = env.router.entryId
            val visit = ScreenVisit()
            val original = GiftGallery(entry, { true }, access, this, { visit }, env.vm.gallery)
            val sameEntry = GiftScreenOrigin(entry) { true }
            requireNotNull(original.begin(sameEntry))
            visit.end()

            val recreatedVisit = ScreenVisit()
            val recreated = GiftGallery(entry, { true }, access, this, { recreatedVisit }, env.vm.gallery)
            val otherEntry = GiftGallery("other-entry", { true }, access, this, { recreatedVisit }, env.vm.gallery)
            assertTrue(recreated.isPending)
            assertNull(otherEntry.captureRestoredHandler())
            runCurrent()
            assertTrue(env.router.replacedFrom.isEmpty())

            requireNotNull(recreated.captureRestoredHandler())(ImageToQrCodeResult.SingleCode(LINK))
            advanceUntilIdle()
            assertEquals(LINK, env.store.take(env.router.redeemReplacingGiftCardScan().single().linkId))
            assertFalse(recreated.isPending)
        }

    @Test
    fun aRecreatedPickerCanCancelOrDiscardAnImageFromARevokedGrant() =
        runTest(dispatcher) {
            val env = Env()
            val access = AppAccessSession().apply { unlock() }
            val entry = env.router.entryId
            val origin = GiftScreenOrigin(entry) { true }
            val resumed = ScreenVisit()
            val original = GiftGallery(entry, { true }, access, this, { resumed }, env.vm.gallery)
            val recreated = GiftGallery(entry, { true }, access, this, { resumed }, env.vm.gallery)
            requireNotNull(original.begin(origin))

            requireNotNull(recreated.captureRestoredHandler())(null)
            assertFalse(recreated.isPending)
            requireNotNull(recreated.begin(origin))
            access.lock()
            access.unlock()

            requireNotNull(recreated.captureRestoredHandler())(ImageToQrCodeResult.SingleCode(LINK))
            runCurrent()
            assertTrue(env.router.replacedFrom.isEmpty())
            assertFalse(recreated.isPending)

            val current = requireNotNull(recreated.begin(origin))
            current(ImageToQrCodeResult.SingleCode(LINK))
            advanceUntilIdle()
            assertEquals(LINK, env.store.take(env.router.redeemReplacingGiftCardScan().single().linkId))
        }

    @Test
    fun recreationDuringDecodeReleasesTheOriginalPickerRequest() = runTest(dispatcher) {
        val env = Env()
        val access = AppAccessSession().apply { unlock() }
        val entry = env.router.entryId
        val origin = GiftScreenOrigin(entry) { true }
        val original = GiftGallery(entry, { true }, access, this, { ScreenVisit() }, env.vm.gallery)
        val callback = requireNotNull(original.begin(origin))
        val decoding = launch { deliverDecodedImage(callback) { awaitCancellation() } }
        runCurrent()
        assertTrue(original.isPending)

        decoding.cancelAndJoin()

        val recreated = GiftGallery(entry, { true }, access, this, { ScreenVisit() }, env.vm.gallery)
        assertFalse(recreated.isPending)
        val replacement = requireNotNull(recreated.begin(origin))
        callback(null)
        assertTrue(recreated.isPending)
        replacement(null)
        assertFalse(recreated.isPending)
    }

    private class Env(
        isFromExternalLink: Boolean = false
    ) {
        val store = GiftCardLinkStoreImpl()
        val router = RecordingNavigationRouter()
        val origin = GiftScreenOrigin(router.entryId) { true }
        val vm =
            ScanGiftCardVM(
                args = ScanGiftCardArgs(isFromExternalLink = isFromExternalLink),
                navigateToRedeemGiftCard = navigateToRedeemGiftCard(store, router),
                navigationRouter = router
            )
    }

    private companion object {
        const val LINK = "https://gift.zodl.com/#v=1&key=zgift1test&height=3100000"
        const val LINK_SECRET = "zgift1test"
        const val VIZOR_LINK = "https://link.vizor.cash/payment-links/open#v3=abc"
    }
}
