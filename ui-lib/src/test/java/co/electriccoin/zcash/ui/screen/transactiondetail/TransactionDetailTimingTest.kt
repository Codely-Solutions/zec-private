package co.electriccoin.zcash.ui.screen.transactiondetail

import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.ShieldTransaction
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByDateTime
import io.mockk.mockk
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals

class TransactionDetailTimingTest {
    private val mapper = CommonTransactionDetailMapper()
    private val id = TransactionId.new(ByteArray(32))
    private val amount = Zatoshi(1)
    private val overview = mockk<TransactionOverview>()

    @Test
    fun missingTimeUsesTheRecordedStatus() {
        val scenarios = listOf(
            SendTransaction.Failed(id, amount, null, 0, null, emptyList(), overview, null) to
                R.string.swapAndPay_status_failed,
            SendTransaction.Pending(id, amount, null, 0, null, emptyList(), overview, null) to
                R.string.transactionHistory_pending,
            SendTransaction.Success(id, amount, null, 0, null, emptyList(), overview, null) to
                R.string.swapAndPay_status_success,
            ReceiveTransaction.Failed(id, amount, null, 0, emptyList(), overview, null) to
                R.string.swapAndPay_status_failed,
            ShieldTransaction.Failed(id, amount, 0, null, emptyList(), null, overview, null) to
                R.string.swapAndPay_status_failed
        )
        for ((transaction, expected) in scenarios) {
            assertEquals(stringRes(expected), mapper.createLocalTransactionTiming(transaction))
        }
    }

    @Test
    fun missingSwapFundingTimestampDoesNotImplySettlement() {
        assertEquals(
            stringRes(R.string.transactionHistory_pending),
            mapper.createTransactionDetailTimestamp(null)
        )
    }

    @Test
    fun availableTimeKeepsTheLocalFormattedTimestamp() {
        val time = Instant.EPOCH
        val confirmed = ReceiveTransaction.Success(id, amount, time, 0, emptyList(), overview, null)
        assertEquals(
            stringResByDateTime(zonedDateTime = time.atZone(ZoneId.systemDefault()), useFullFormat = true),
            mapper.createLocalTransactionTiming(confirmed)
        )
    }
}
