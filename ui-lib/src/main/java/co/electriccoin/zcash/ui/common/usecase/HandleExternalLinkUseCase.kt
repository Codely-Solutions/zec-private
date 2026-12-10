package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.ExternalPaymentScanRequest
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStore
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan

/**
 * Routes links that reach the app from outside (VIEW intents, app links). Their content is never used: another app
 * could have altered it on its way in. As with ZIP 321 `zcash:` URIs, which go to [ThirdPartyScan] and from there to
 * the app's own scanner, the user is asked to scan the code again with the app.
 *
 * A gift card link opens the gift card scanner once the wallet is ready, see
 * [NavigateToRedeemGiftCardUseCase.openRequestedInAppScan]. Only the link's host is looked at to tell the two apart.
 */
class HandleExternalLinkUseCase(
    private val giftCardLinkStore: GiftCardLinkStore,
    private val paymentScan: ExternalPaymentScanRequest,
) {
    /**
     * @param scheme the manifest-recognized URI scheme.
     * @param host the public hostname used to recognize a gift link.
     * @param isRedelivery whether the intent is one that was already handled (a recreated activity, a relaunch from
     * recents).
     * @return whether to drop the recognized URI from the intent.
     */
    operator fun invoke(
        scheme: String?,
        host: String?,
        isRedelivery: Boolean
    ): Boolean {
        val gift = scheme.equals("https", ignoreCase = true) && host.equals(GIFT_CARD_HOST, ignoreCase = true)
        val payment = scheme.equals("zcash", ignoreCase = true)
        if (!isRedelivery) {
            when {
                gift -> giftCardLinkStore.requestInAppScan()
                payment -> paymentScan.request()
            }
        }
        return gift || payment
    }

    companion object {
        /** Must match the app link intent filter in the app module's manifest. */
        const val GIFT_CARD_HOST = "gift.zodl.com"
    }
}
