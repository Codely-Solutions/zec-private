package co.electriccoin.zcash.ui.screen.redeemgift

import co.electriccoin.zcash.ui.ExternalPaymentScanRequest
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStore
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.repository.GiftCardRepository
import co.electriccoin.zcash.ui.common.usecase.HandleExternalLinkUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToRedeemGiftCardUseCase
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import io.mockk.confirmVerified
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Gift card links that come from outside the app are never parsed nor redeemed: like ZIP 321 `zcash:` URIs, they only
 * make the app ask the user to scan the card with the app itself. What the scanner then does with an in-app scan is
 * covered by [ScanGiftCardVMTest].
 */
class ExternalGiftCardLinkTest {
    @Test
    fun externalGiftLinkOpensTheGiftCardScannerWithoutKeepingTheLink() {
        val store = spyk(GiftCardLinkStoreImpl())
        val giftCardRepository = mockk<GiftCardRepository>()
        val router = RecordingNavigationRouter()
        val handleExternalLink = HandleExternalLinkUseCase(store, ExternalPaymentScanRequest())
        val navigateToRedeemGiftCard = NavigateToRedeemGiftCardUseCase(giftCardRepository, store, router)

        assertTrue(handleExternalLink("https", "gift.zodl.com", isRedelivery = false))
        assertTrue(router.forwardedRoutes.isEmpty())
        assertTrue(store.isInAppScanRequested.value)

        navigateToRedeemGiftCard.openRequestedInAppScan()

        assertEquals(listOf<Any>(ScanGiftCardArgs(isFromExternalLink = true)), router.forwardedRoutes)
        assertTrue(router.replacedRoutes.isEmpty())
        assertFalse(store.isInAppScanRequested.value)
        verify(exactly = 0) { store.stash(any()) }
        verify(exactly = 0) { giftCardRepository.isGiftCardLink(any()) }
        confirmVerified(giftCardRepository)
    }

    @Test
    fun hostIsMatchedIgnoringCase() {
        val store = GiftCardLinkStoreImpl()

        assertTrue(HandleExternalLinkUseCase(store, ExternalPaymentScanRequest())("HTTPS", "GIFT.ZODL.COM", false))
        assertTrue(store.isInAppScanRequested.value)
    }

    @Test
    fun redeliveredGiftLinkDoesNotAskAgain() {
        val store = GiftCardLinkStoreImpl()
        val payment = ExternalPaymentScanRequest()

        assertTrue(HandleExternalLinkUseCase(store, payment)("https", "gift.zodl.com", isRedelivery = true))

        assertFalse(store.isInAppScanRequested.value)
        assertFalse(payment.changes.value)
    }

    @Test
    fun lockedPaymentLinkOpensTheThirdPartyScanOnceAfterUnlock() = runTest {
        val store = mockk<GiftCardLinkStore>()
        val scan = ExternalPaymentScanRequest()
        val handler = HandleExternalLinkUseCase(store, scan)
        val delivered = mutableListOf<NavigationCommand>()

        assertTrue(handler("zcash", null, isRedelivery = false))
        scan.present({ false }) { _, _ -> error("Locked host must not navigate") }
        assertTrue(scan.changes.value)
        scan.present({ true }) { _, _ -> false }
        assertTrue(scan.changes.value)
        repeat(2) {
            scan.present({ true }) { command, allowed ->
                assertTrue(allowed())
                delivered += command
                true
            }
        }
        assertEquals<List<NavigationCommand>>(listOf(NavigationCommand.Forward(listOf(ThirdPartyScan))), delivered)
        assertFalse(scan.changes.value)
        assertTrue(handler("zcash", null, isRedelivery = true))
        assertFalse(scan.changes.value)
        confirmVerified(store)
    }

    @Test
    fun otherHostsAreNotTreatedAsGiftLinks() {
        val store = GiftCardLinkStoreImpl()
        val payment = ExternalPaymentScanRequest()

        assertFalse(HandleExternalLinkUseCase(store, payment)("https", "gift.zodl.com.evil.example", false))

        assertFalse(store.isInAppScanRequested.value)
        assertFalse(payment.changes.value)
    }

    @Test
    fun noScannerIsOpenedWithoutARequest() {
        val router = RecordingNavigationRouter()

        NavigateToRedeemGiftCardUseCase(mockk(), GiftCardLinkStoreImpl(), router).openRequestedInAppScan()

        assertTrue(router.forwardedRoutes.isEmpty())
    }
}
