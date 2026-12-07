package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletServerSelection
import co.electriccoin.zcash.ui.common.provider.WalletServerSelectionProvider
import co.electriccoin.zcash.ui.common.provider.WalletTransportAccess
import co.electriccoin.zcash.ui.common.provider.WalletTransportUnavailableBeforeSubmission
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProposalSubmissionOutcomeTest {
    private val endpoint = LightWalletEndpoint("synthetic.invalid", 443, true)
    private val transaction = CreatedTransaction(
        FirstClassByteArray(ByteArray(32) { it.toByte() }),
        FirstClassByteArray(byteArrayOf(1, 2)),
        null,
    )
    private val accepted = TransactionSubmitResult.Success(transaction.txId)
    private val synchronizer = mockk<SdkSynchronizer>(relaxed = true)
    private val broadcaster = synchronizer.broadcaster
    private val serverSelection = mockk<WalletServerSelectionProvider> {
        coEvery { getServerSelection() } returns WalletServerSelection(endpoint, isAutomatic = true)
    }
    private val transportGate = WalletSdkTransportGate()
    private val synchronizerProvider = mockk<SynchronizerProvider> {
        coEvery { getSynchronizer() } returns this@ProposalSubmissionOutcomeTest.synchronizer
    }
    private val source = ProposalDataSourceImpl(
        synchronizerProvider = synchronizerProvider,
        lightWalletEndpointProvider = mockk { every { getEndpoints() } returns listOf(endpoint) },
        walletServerSelectionProvider = serverSelection,
        walletTransport = WalletTransportAccess(transportGate),
    )

    @Test
    fun suspendedTransportRefusesSoftwareAndHardwareBeforeSdkEntry() = runBlocking {
        transportGate.whileRecoveringSeed {
            assertFailsWith<WalletTransportUnavailableBeforeSubmission> {
                source.submitTransaction(proposal = mockk(), usk = mockk(), beforeCreation = { error("Entered SDK") })
            }
            assertFailsWith<WalletTransportUnavailableBeforeSubmission> {
                source.submitTransaction(pcztWithProofs = mockk(), pcztWithSignatures = mockk())
            }
            assertFailsWith<WalletTransportUnavailableBeforeSubmission> {
                source.addProofsToPczt(mockk()) { error("Entered proof preparation") }
            }
        }

        coVerify(exactly = 0) { synchronizerProvider.getSynchronizer() }
        coVerify(exactly = 0) { broadcaster.createProposedTransactions(any(), any()) }
        coVerify(exactly = 0) { broadcaster.createTransactionFromPczt(any(), any()) }
        coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
    }

    @Test
    fun realCancellationRemainsCancellationBeforeSdkEntry() = runBlocking {
        coEvery { synchronizerProvider.getSynchronizer() } throws CancellationException("Cancelled fixture")
        assertFailsWith<CancellationException> { source.submitTransaction(proposal = mockk(), usk = mockk()) }
        coVerify(exactly = 0) { broadcaster.createProposedTransactions(any(), any()) }
    }

    @Test
    fun refusalBeforeCreationPropagatesWithoutSdkEntry() = runBlocking {
        assertFailsWith<IllegalStateException> {
            source.submitTransaction(proposal = mockk(), usk = mockk(), beforeCreation = { error("Stale review") })
        }
        coVerify(exactly = 0) { broadcaster.createProposedTransactions(any(), any()) }
    }

    @Test
    fun unreadableEndpointsRefuseSoftwareAndHardwareBeforeNativeCreation() = runBlocking {
        coEvery { serverSelection.getServerSelection() } throws IllegalStateException("Unavailable fixture")
        assertFailsWith<IllegalStateException> { source.submitTransaction(proposal = mockk(), usk = mockk()) }
        assertFailsWith<IllegalStateException> {
            source.submitTransaction(pcztWithProofs = mockk(), pcztWithSignatures = mockk())
        }

        coVerify(exactly = 0) { broadcaster.createProposedTransactions(any(), any()) }
        coVerify(exactly = 0) { broadcaster.createTransactionFromPczt(any(), any()) }
        coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
    }

    @Test
    fun failedCreationWithUnknownPersistenceReturnsPending() = runBlocking {
        coEvery { broadcaster.createProposedTransactions(any(), any()) } throws IllegalStateException("SDK fixture")

        val result = source.submitTransaction(proposal = mockk(), usk = mockk())

        assertEquals(pending(), result)
        coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
    }

    @Test
    fun refusalAtAppEndpointPreservesTheCreatedId() = runBlocking {
        coEvery { broadcaster.createProposedTransactions(any(), any()) } returns listOf(transaction)

        val result = source.submitTransaction(
            proposal = mockk(), usk = mockk(), beforeFirstSubmission = { error("Stale review") },
        )

        assertEquals(pending(accepted.txIdString()), result)
        coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
    }

    @Test
    fun aRouteThatBecomesUnreadableAfterCreationKeepsTheCreatedIdWithoutBroadcasting() = runBlocking {
        var reads = 0
        coEvery { serverSelection.getServerSelection() } coAnswers {
            if (reads++ == 0) WalletServerSelection(endpoint, isAutomatic = true)
            else error("Later route refresh failed")
        }
        coEvery { broadcaster.createProposedTransactions(any(), any()) } returns listOf(transaction)

        val result = source.submitTransaction(proposal = mockk(), usk = mockk())

        assertEquals(pending(accepted.txIdString()), result)
        coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
    }

    @Test
    fun walletRefreshFailurePreservesAcknowledgedSubmission() = runBlocking {
        coEvery { broadcaster.createProposedTransactions(any(), any()) } returns listOf(transaction)
        coEvery { broadcaster.submit(transaction, endpoint) } returns accepted
        coEvery { synchronizer.refreshTransactions() } throws IllegalStateException("Refresh fixture")

        val result = source.submitTransaction(proposal = mockk(), usk = mockk())

        assertEquals(SubmitResult.Success(listOf(accepted.txIdString())), result)
        coVerify(exactly = 1) { broadcaster.submit(transaction, endpoint) }
        coVerify(exactly = 1) { synchronizer.refreshTransactions() }
    }

    private fun pending(vararg ids: String) =
        SubmitResult.GrpcFailure(ids.toList(), reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN)
}
