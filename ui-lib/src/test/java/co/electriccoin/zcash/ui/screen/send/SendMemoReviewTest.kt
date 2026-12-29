package co.electriccoin.zcash.ui.screen.send

import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.memoForReview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SendMemoReviewTest {
    private val memo = MemoState.new("reference")
    private val tooLong = MemoState.new("x".repeat(513))

    @Test
    fun publicRecipientsRequireExplicitDiscardAndPositiveAmount() {
        for (type in listOf(AddressType.Tex, AddressType.Transparent)) {
            for (draft in listOf(memo, tooLong, MemoState.TooLong("", 600))) {
                assertNull(type.memoForReview(Zatoshi(1), draft))
            }
            val empty = MemoState.new("")
            assertEquals("", type.memoForReview(Zatoshi(1), empty))
            assertNull(type.memoForReview(Zatoshi(0), empty))
        }
    }

    @Test
    fun returningToShieldedRestoresMemoValidationAndMemoOnlyPayments() {
        assertNull(AddressType.Unified.memoForReview(Zatoshi(1), tooLong))
        assertEquals("reference", AddressType.Unified.memoForReview(Zatoshi(0), memo))
        assertNull(AddressType.Unified.memoForReview(null, memo))
    }
}
