package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.util.CloseableScopeHolderImpl
import kotlinx.coroutines.test.runTest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PaymentBroadcastAdmissionTest {
    @Test
    fun aRefusedFirstBroadcastPreventsEveryEndpointFromSubmitting() = runTest {
        val decisions = AtomicInteger()
        val broadcasts = AtomicInteger()
        val submitter = MultiEndpointTransactionSubmitter(
            closeableScopeHolder = CloseableScopeHolderImpl(backgroundScope),
            logger = noOpLogger,
            beforeFirstSubmission = {
                decisions.incrementAndGet()
                error("Reviewed payment lost its approval")
            },
            submit = { transaction, _ ->
                broadcasts.incrementAndGet()
                TransactionSubmitResult.Success(transaction.txId)
            },
        )

        assertFailsWith<IllegalStateException> {
            submitter.submitTransactions(
                listOf(transaction(1), transaction(2)),
                listOf(endpoint("first.example"), endpoint("second.example")),
                LOG_TAG
            )
        }
        assertEquals(1, decisions.get())
        assertEquals(0, broadcasts.get())
    }

    @Test
    fun successfulFirstBroadcastAdmissionIsSharedByLaterLegs() = runTest {
        val decisions = AtomicInteger()
        val broadcasts = AtomicInteger()
        val submitter = MultiEndpointTransactionSubmitter(
            closeableScopeHolder = CloseableScopeHolderImpl(backgroundScope),
            logger = noOpLogger,
            beforeFirstSubmission = { decisions.incrementAndGet() },
            submit = { transaction, _ ->
                broadcasts.incrementAndGet()
                TransactionSubmitResult.Success(transaction.txId)
            },
        )
        assertEquals(
            2,
            submitter.submitTransactions(
                listOf(transaction(1), transaction(2)),
                listOf(endpoint("manual.example")),
                LOG_TAG
            ).size
        )
        assertEquals(1, decisions.get())
        assertEquals(2, broadcasts.get())
    }

    private fun transaction(index: Int) =
        CreatedTransaction(
            txId = FirstClassByteArray(byteArrayOf(index.toByte())),
            raw = FirstClassByteArray(byteArrayOf(index.toByte(), index.toByte())),
            expiryHeight = null
        )

    private fun endpoint(host: String) =
        LightWalletEndpoint(
            host = host,
            port = 443,
            isSecure = true
        )

    private companion object {
        const val LOG_TAG = "[MultiSubmitTest]"

        val noOpLogger =
            object : MultiEndpointTransactionSubmitterLogger {
                override fun info(message: () -> String) = Unit

                override fun warn(message: () -> String) = Unit

                override fun error(message: () -> String) = Unit
            }
    }
}
