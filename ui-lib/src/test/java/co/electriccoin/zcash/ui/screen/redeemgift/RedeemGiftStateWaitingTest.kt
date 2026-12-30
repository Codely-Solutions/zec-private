package co.electriccoin.zcash.ui.screen.redeemgift

import cash.z.ecc.android.sdk.model.Zatoshi
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * Let the display sleep when a pending card stops refreshing.
 */
class RedeemGiftStateWaitingTest {
    private fun isWaiting(state: RedeemGiftState): Boolean =
        assertIs<RedeemGiftState.CardStatus>(state).status.isWaiting

    @Test
    fun checkingPendingAndRedeemingKeepTheScreenAwake() {
        assertEquals(true, isWaiting(RedeemGiftState.checking(onBack = {})))
        assertEquals(true, isWaiting(RedeemGiftState.redeeming()))
        assertEquals(
            true,
            isWaiting(
                RedeemGiftState.pending(
                    amount = Zatoshi(AMOUNT),
                    isRechecking = false,
                    onCheckAgain = {},
                    onClose = {}
                )
            )
        )
    }

    @Test
    fun aFailedRefreshAllowsSleepUntilTheCardIsVerifiedAgain() {
        fun pending(stale: Boolean, checking: Boolean = false) =
            RedeemGiftState.pending(
                amount = Zatoshi(AMOUNT),
                isRechecking = checking,
                onCheckAgain = {},
                onClose = {},
                refreshFailed = stale,
            )

        assertEquals(false, isWaiting(pending(stale = true)))
        assertEquals(false, isWaiting(pending(stale = true, checking = true)))
        assertEquals(true, isWaiting(pending(stale = false)))
    }

    @Test
    fun theOtherStatusesDoNot() {
        assertEquals(
            false,
            isWaiting(RedeemGiftState.empty(isDust = false, isRechecking = false, onCheckAgain = {}, onClose = {}))
        )
    }

    private companion object {
        const val AMOUNT = 10_000L
    }
}
