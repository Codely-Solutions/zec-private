package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.util.CloseableScopeHolderImpl
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class BroadcastTransportFenceTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun remainingEndpointCallbacksPreventAutomaticSwitchAfterSuccessUntilTheyDrain() = runTest {
        val transport = WalletTransportAccess()
        val fast = endpoint("fast.example.com")
        val slow = endpoint("slow.example.com")
        val transaction = CreatedTransaction(
            txId = FirstClassByteArray(byteArrayOf(72)),
            raw = FirstClassByteArray(byteArrayOf(72, 72)),
            expiryHeight = null,
        )
        val workerScope = CoroutineScope(
            backgroundScope.coroutineContext + SupervisorJob(backgroundScope.coroutineContext[Job])
        )
        val graceMillis = 100L
        val result = transport.whileOperating { lease ->
            val submitter = MultiEndpointTransactionSubmitter(
                closeableScopeHolder = CloseableScopeHolderImpl(workerScope),
                gracePeriod = graceMillis.milliseconds,
                logger = quiet,
                onDrained = lease.retainUntilDrain(),
                submit = { _, target ->
                    if (target == slow) awaitCancellation()
                    TransactionSubmitResult.Success(transaction.txId)
                }
            )
            submitter.submitTransactions(listOf(transaction), listOf(fast, slow), "[TransportFenceTest]")
        }
        assertIs<TransactionSubmitResult.Success>(result.single())

        var switched = false
        transport.ifIdleSwitch { switched = true }
        assertFalse(switched)
        advanceTimeBy(graceMillis)
        runCurrent()

        transport.ifIdleSwitch { switched = true }
        assertTrue(switched)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun migrationRouteReadsAfterAdmissionAndBlocksServerChangesUntilTheCallEnds() = runTest {
        val gate = WalletSdkTransportGate()
        val transport = WalletTransportAccess(gate)
        val first = endpoint("old.example.com")
        val next = LightWalletEndpoint(host = "new.example.com", port = 9067, isSecure = false)
        var selected = first
        val entered = CompletableDeferred<LightWalletEndpoint>()
        val finish = CompletableDeferred<Unit>()
        val submit = async {
            transport.withStableEndpoint {
                val admitted = selected
                entered.complete(admitted)
                finish.await()
                admitted
            }
        }
        assertEquals(first, entered.await())
        assertNull(transport.ifIdleSwitch { selected = next })
        val manual = launch { transport.switchWhenIdle { selected = next } }
        runCurrent()
        assertFalse(manual.isCompleted)

        finish.complete(Unit)
        assertEquals(first, submit.await())
        manual.join()
        assertEquals(next, transport.withStableEndpoint { selected })
        gate.whileRecoveringSeed {
            assertNull(transport.withStableEndpoint { error("Recovery cannot admit a migration") })
        }
        assertEquals(next, transport.withStableEndpoint { selected })
    }

    private fun endpoint(host: String) = LightWalletEndpoint(host = host, port = 443, isSecure = true)

    private val quiet = object : MultiEndpointTransactionSubmitterLogger {
        override fun info(message: () -> String) = Unit

        override fun warn(message: () -> String) = Unit

        override fun error(message: () -> String) = Unit
    }
}
