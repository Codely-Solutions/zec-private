package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.exception.LedgerException
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.ledger.LedgerSigningProgress
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.LedgerBindingUnusableException
import co.electriccoin.zcash.ui.common.model.LedgerIssue
import co.electriccoin.zcash.ui.common.model.LedgerIssueKind
import co.electriccoin.zcash.ui.common.model.LedgerIssueRetry
import co.electriccoin.zcash.ui.common.model.LedgerSigningState
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import io.mockk.clearMocks
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import java.math.BigDecimal

/**
 * The Ledger signing session: the connect/sign state machine, retry over a kept link versus a
 * rescan, cancellation, submission, and the generation guard that keeps a session that already
 * unwound from overwriting the one that replaced it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LedgerProposalRepositoryTest : LedgerProposalRepositoryTestBase() {
    @Test
    fun expiredQuoteReleasesRetainedLinkInsteadOfRequestingAnotherSignature() = runTest(dispatcher) {
        val account = ledgerAccount()
        givenPczt(account)
        runCurrent()
        var expires = Instant.parse("2100-01-01T00:00:00Z")
        val quote = mockk<SwapQuote> { every { deadline } answers { expires } }
        val approval = repository.hardwarePayments.approve(
            checkNotNull(repository.transactionProposal.value), account, SwapQuoteData.Success(quote),
        ) { true }
        every { ledgerSigningDataSource.isLinked } returns false
        val rejected = mockk<LedgerException.UserRejected>(relaxed = true) { every { isRestartable } returns true }
        coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } throws rejected
        repository.startApprovedSigning(approval)
        every { ledgerSigningDataSource.isLinked } returns true
        runCurrent()
        val failure = assertIs<LedgerSigningState.Failed>(repository.signingState.value)
        assertEquals(LedgerIssueRetry.SAME_LINK, failure.issue.retry)

        expires = Instant.parse("2000-01-01T00:00:00Z")
        repository.retryApprovedSigning(approval)
        runCurrent()
        coVerify(exactly = 1) { ledgerSigningDataSource.sign(any(), any(), any(), any()) }
        coVerify(exactly = 1) { ledgerSigningDataSource.close() }
        assertEquals(
            LedgerIssue.unknownWithoutRetry,
            assertIs<LedgerSigningState.Failed>(repository.signingState.value).issue,
        )
    }

    @Test
    fun quoteExpiringWhileAwaitingProofsAfterSigningCannotBroadcast() = runTest(dispatcher) {
        val proofsGate = CompletableDeferred<Unit>()
        var currentDeadline = Instant.parse("2100-01-01T00:00:00Z")
        val origin = mockk<SwapAsset>(relaxed = true) {
            every { tokenTicker } returns "zec"
            every { chainTicker } returns "zec"
            every { blockchain.chainTicker } returns "zec"
            every { assetId } returns "zec-zec"
            every { decimals } returns 8
        }
        val quote = object : SwapQuote by mockk<SwapQuote>() {
            override val originAsset = origin
            override val mode = SwapMode.EXACT_INPUT
            override val provider = "near"
            override val depositAddress = DynamicSwapAddress("synthetic-deposit")
            override val amountInFormatted = BigDecimal.ONE
            override val deadline: Instant get() = currentDeadline
        }
        val draft = ExactInputSwapTransactionProposal(
            WalletAddress.Unified.new("synthetic-deposit"), Zatoshi(100000000), Memo(""), mockk<Proposal>(), quote
        )
        givenPczt(ledgerAccount(), proofsGate = proofsGate, draft = draft)
        runCurrent()
        every { ledgerSigningDataSource.isLinked } returns true
        coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns Pczt(byteArrayOf(5))
        repository.startApprovedSigning(reviewed)
        runCurrent()
        assertEquals(LedgerSigningState.Signed, repository.signingState.value)
        val submitting = async { runCatching { submitReviewed() } }
        runCurrent()
        assertFalse(submitting.isCompleted)

        currentDeadline = Instant.parse("2000-01-01T00:00:00Z")
        proofsGate.complete(Unit)
        runCurrent()

        assertIs<IllegalArgumentException>(submitting.await().exceptionOrNull())
        coVerify(exactly = 0) { proposalDataSource.submitApprovedTransaction(any(), any()) }
    }

    @Test
    fun progressMapsToTheSigningStatesAsItArrives() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true

            val progress = slot<(LedgerSigningProgress) -> Unit>()
            val signed = Pczt(byteArrayOf(5))
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), capture(progress)) } coAnswers {
                progress.captured(LedgerSigningProgress.IdentifyingDevice)
                assertEquals(LedgerSigningState.Streaming(0, 0), repository.signingState.value)

                progress.captured(LedgerSigningProgress.Streaming(3, 10))
                assertEquals(LedgerSigningState.Streaming(3, 10), repository.signingState.value)

                progress.captured(LedgerSigningProgress.AwaitingReviewOnDevice)
                assertEquals(LedgerSigningState.AwaitingReview, repository.signingState.value)

                progress.captured(LedgerSigningProgress.Signing)
                assertEquals(LedgerSigningState.Signing, repository.signingState.value)

                progress.captured(LedgerSigningProgress.Complete)
                assertEquals(LedgerSigningState.Signing, repository.signingState.value)

                signed
            }

            repository.startApprovedSigning(reviewed)
            runCurrent()

            assertEquals(LedgerSigningState.Signed, repository.signingState.value)
        }

    @Test
    fun submitPassesTheProofsPcztAndTheSignedPcztToSubmitTransaction() =
        runTest(dispatcher) {
            val proofsPczt = Pczt(byteArrayOf(7))
            givenPczt(ledgerAccount(), proofsPczt = proofsPczt)
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            val signed = Pczt(byteArrayOf(5))
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns signed
            val submitResult = mockk<SubmitResult>(relaxed = true)
            val signedPayment = ApprovedSdkPayment.Hardware(proofsPczt, signed)
            coEvery { proposalDataSource.submitApprovedTransaction(signedPayment, any()) } returns submitResult

            repository.startApprovedSigning(reviewed)
            runCurrent()
            assertEquals(LedgerSigningState.Signed, repository.signingState.value)

            val result = submitReviewed()

            assertEquals(submitResult, result)
            coVerify(exactly = 1) { proposalDataSource.submitApprovedTransaction(signedPayment, any()) }
        }

    @Test
    fun userRejectedFailsWithSameLinkAndRetrySignsOverTheSameLinkWithoutARescan() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            var signCalls = 0
            val signed = Pczt(byteArrayOf(5))
            val rejected = mockk<LedgerException.UserRejected>(relaxed = true) { every { isRestartable } returns true }
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } coAnswers {
                signCalls++
                if (signCalls == 1) throw rejected else signed
            }

            repository.startApprovedSigning(reviewed)
            runCurrent()

            val failed = repository.signingState.value
            assertTrue(failed is LedgerSigningState.Failed)
            assertEquals(LedgerIssueKind.REJECTED, failed.issue.kind)
            assertEquals(LedgerIssueRetry.SAME_LINK, failed.issue.retry)

            repository.retryApprovedSigning(reviewed)
            runCurrent()

            assertEquals(LedgerSigningState.Signed, repository.signingState.value)
            coVerify(exactly = 0) { ledgerSigningDataSource.connect(any(), any()) }
        }

    @Test
    fun disconnectedFailsWithReconnectAndRetryRescans() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            var linked = false
            every { ledgerSigningDataSource.isLinked } answers { linked }
            coEvery { ledgerSigningDataSource.connect(any(), any()) } answers { linked = true }
            var signCalls = 0
            val signed = Pczt(byteArrayOf(5))
            val disconnected = mockk<LedgerException.Disconnected>(relaxed = true)
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } coAnswers {
                signCalls++
                if (signCalls == 1) {
                    linked = false
                    throw disconnected
                } else {
                    signed
                }
            }

            devices.value = listOf(device("AA"))
            repository.startApprovedSigning(reviewed)
            runCurrent()
            advanceTimeBy(1.seconds)
            runCurrent()

            val failed = repository.signingState.value
            assertTrue(failed is LedgerSigningState.Failed)
            assertEquals(LedgerIssueRetry.RECONNECT, failed.issue.retry)

            repository.retryApprovedSigning(reviewed)
            runCurrent()
            advanceTimeBy(1.seconds)
            runCurrent()

            assertEquals(LedgerSigningState.Signed, repository.signingState.value)
            coVerify(exactly = 2) { ledgerSigningDataSource.connect(any(), any()) }
        }

    @Test
    fun cancelSigningClosesTheLinkAndKeepsTheProposalPcztAndProofs() =
        runTest(dispatcher) {
            val proofsPczt = Pczt(byteArrayOf(7))
            val proofsGate = CompletableDeferred<Unit>()
            var proofsCancelled = false
            val pczt =
                givenPczt(
                    ledgerAccount(),
                    proofsPczt = proofsPczt,
                    proofsGate = proofsGate,
                    onProofsCancelled = { proofsCancelled = true }
                )
            runCurrent()
            clearMocks(ledgerSigningDataSource, answers = false)

            repository.startApprovedSigning(reviewed)
            runCurrent()

            repository.cancelSigning()
            runCurrent()

            assertNull(repository.signingState.value)
            coVerify(exactly = 1) { ledgerSigningDataSource.close() }
            assertSame(pczt, repository.hardwarePayments.preparedPayment()?.pczt)
            assertNotNull(repository.transactionProposal.value)
            assertFalse(proofsCancelled)

            every { ledgerSigningDataSource.isLinked } returns true
            val signed = Pczt(byteArrayOf(5))
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns signed
            val submitResult = mockk<SubmitResult>(relaxed = true)
            val signedPayment = ApprovedSdkPayment.Hardware(proofsPczt, signed)
            coEvery { proposalDataSource.submitApprovedTransaction(signedPayment, any()) } returns submitResult
            repository.startApprovedSigning(reviewed)
            runCurrent()
            proofsGate.complete(Unit)
            runCurrent()

            assertEquals(submitResult, submitReviewed())
            coVerify(exactly = 1) { proposalDataSource.addProofsToPczt(any()) }
        }

    @Test
    fun cancellingOrClearingWithNoSessionOrLinkLeavesTheLinkAlone() =
        runTest(dispatcher) {
            repository.cancelSigning()
            repository.clear()
            runCurrent()

            coVerify(exactly = 0) { ledgerSigningDataSource.close() }
            assertNull(repository.signingState.value)
        }

    @Test
    fun clearResetsTheProposalPcztProofsAndSigningState() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()

            repository.clear()
            runCurrent()

            assertNull(repository.transactionProposal.value)
            assertNull(repository.submitState.value)
            assertNull(repository.hardwarePayments.preparedPayment()?.pczt)
            assertNull(repository.signingState.value)
        }

    @Test
    fun submitAwaitsTheProofsJobAndSurfacesItsError() =
        runTest(dispatcher) {
            val proofsError = mockk<PcztException.AddProofsToPcztException>(relaxed = true)
            val proofsGate = CompletableDeferred<Unit>()
            givenPczt(ledgerAccount(), proofsError = proofsError, proofsGate = proofsGate)
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns Pczt(byteArrayOf(5))

            repository.startApprovedSigning(reviewed)
            runCurrent()
            assertEquals(LedgerSigningState.Signed, repository.signingState.value)

            val submitting = async { runCatching { submitReviewed() } }
            runCurrent()
            assertFalse(submitting.isCompleted)

            proofsGate.complete(Unit)
            runCurrent()

            assertTrue(submitting.isCompleted)
            assertSame(proofsError, submitting.await().exceptionOrNull())
        }

    @Test
    fun createPcztFromProposalStartsACleanSubmissionCycle() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns Pczt(byteArrayOf(5))
            val submitResult = mockk<SubmitResult>(relaxed = true)
            coEvery { proposalDataSource.submitApprovedTransaction(any(), any()) } returns submitResult
            repository.startApprovedSigning(reviewed)
            runCurrent()
            submitReviewed()
            assertFalse(repository.hardwarePayments.hasSignature(reviewed))

            repository.createPCZTFromProposal()
            runCurrent()

            assertNull(repository.submitState.value)
            assertNull(repository.signingState.value)
            assertFailsWith<kotlinx.coroutines.CancellationException> { submitReviewed() }
        }

    /**
     * The retry arrives while the failed session is still inside its own publish of the failure,
     * i.e. while its job is still active.
     */

    @Test
    fun retryWhileTheFailedSessionIsStillUnwindingStartsANewSession() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            var signCalls = 0
            val signed = Pczt(byteArrayOf(5))
            val rejected = mockk<LedgerException.UserRejected>(relaxed = true)
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } coAnswers {
                signCalls++
                if (signCalls == 1) throw rejected else signed
            }
            var retried = false
            backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
                repository.signingState.collect { state ->
                    if (state is LedgerSigningState.Failed && !retried) {
                        retried = true
                        repository.retryApprovedSigning(reviewed)
                    }
                }
            }

            repository.startApprovedSigning(reviewed)
            runCurrent()

            assertTrue(retried)
            assertEquals(2, signCalls)
            assertEquals(LedgerSigningState.Signed, repository.signingState.value)
        }

    @Test
    fun aCorruptStoredBindingFailsWithUnboundAndOffersNoRetry() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } throws
                LedgerBindingUnusableException(IllegalArgumentException("corrupt"))

            repository.startApprovedSigning(reviewed)
            runCurrent()

            val failed = repository.signingState.value
            assertTrue(failed is LedgerSigningState.Failed)
            assertEquals(LedgerIssueKind.UNBOUND, failed.issue.kind)
            assertEquals(LedgerIssueRetry.NONE, failed.issue.retry)
        }

    @Test
    fun anUnboundAccountFailsWithUnboundAndOffersNoRetry() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount(bound = false))
            runCurrent()

            repository.startApprovedSigning(reviewed)
            runCurrent()

            val failed = repository.signingState.value
            assertTrue(failed is LedgerSigningState.Failed)
            assertEquals(LedgerIssueKind.UNBOUND, failed.issue.kind)
            assertEquals(LedgerIssueRetry.NONE, failed.issue.retry)
            coVerify(exactly = 0) { ledgerSigningDataSource.connect(any(), any()) }
        }

    /**
     * Simulates a session that is cancelled and immediately replaced while its own `sign` call is
     * still outstanding, by draining the replacement to completion from inside the outstanding
     * call's mock before it finally resolves — the "late" resolution can then only be published if
     * the generation guard is missing.
     */

    @Test
    fun aLateFailureFromACancelledSessionNeverOverwritesTheSessionThatReplacedIt() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            var signCalls = 0
            val signed = Pczt(byteArrayOf(5))
            val disconnected = mockk<LedgerException.Disconnected>(relaxed = true)
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } coAnswers {
                signCalls++
                if (signCalls == 1) {
                    repository.cancelSigning()
                    repository.startApprovedSigning(reviewed)
                    dispatcher.scheduler.runCurrent()
                    throw disconnected
                } else {
                    signed
                }
            }

            repository.startApprovedSigning(reviewed)
            runCurrent()

            assertEquals(LedgerSigningState.Signed, repository.signingState.value)
            assertEquals(2, signCalls)
        }

    @Test
    fun aRefusedSignedSessionFailsWithoutARetry() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            every { ledgerSigningDataSource.isLinked } returns true
            coEvery { ledgerSigningDataSource.sign(any(), any(), any(), any()) } returns Pczt(byteArrayOf(5))
            repository.startApprovedSigning(reviewed)
            runCurrent()
            assertEquals(LedgerSigningState.Signed, repository.signingState.value)

            repository.refusedApprovedSubmission(reviewed)

            val failed = repository.signingState.value
            assertTrue(failed is LedgerSigningState.Failed)
            assertEquals(LedgerIssueKind.UNKNOWN, failed.issue.kind)
            assertEquals(LedgerIssueRetry.NONE, failed.issue.retry)
        }

    @Test
    fun failingASessionThatIsNotSignedChangesNothing() =
        runTest(dispatcher) {
            givenPczt(ledgerAccount())
            runCurrent()
            repository.startApprovedSigning(reviewed)
            runCurrent()
            assertEquals(LedgerSigningState.Scanning, repository.signingState.value)

            repository.refusedApprovedSubmission(reviewed)

            assertEquals(LedgerSigningState.Scanning, repository.signingState.value)
        }

    @Test
    fun aRetiredApprovalCannotStartSigning() = runTest(dispatcher) {
        givenPczt(ledgerAccount())
        repository.clear()
        repository.startApprovedSigning(reviewed)
        runCurrent()
        assertNull(repository.signingState.value)
        coVerify(exactly = 0) { ledgerSigningDataSource.sign(any(), any(), any(), any()) }
    }
}
