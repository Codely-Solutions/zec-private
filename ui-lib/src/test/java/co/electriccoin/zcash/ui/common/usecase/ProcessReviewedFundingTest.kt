package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.SwapTransactionProposal
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapFundingReservation
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

@OptIn(ExperimentalCoroutinesApi::class)
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class ProcessReviewedFundingTest {
    private val metadata = mockk<MetadataRepository>(relaxed = true)
    private val swaps = mockk<SwapRepository>(relaxed = true)
    private val deadline = kotlin.time.Instant.fromEpochSeconds(2_000_000_000)
    private val proposal = mockk<SwapTransactionProposal> {
        io.mockk.every { this@mockk.quote.deadline } returns this@ProcessReviewedFundingTest.deadline
    }
    private val account = EditAccountFixtures.zodl()

    @Test
    fun duplicateDepositCannotReachWalletOrNotifyProvider() = runTest {
        coEvery { metadata.reserveSwapFunding(any()) } returns false
        val funding = ProcessSwapTransactionUseCase(metadata, swaps)
        assertFailsWith<SwapReservationRefusedException> {
            funding.submitReviewedFunding(proposal, account, { true }) {
                throw AssertionError("Duplicate deposit reached the wallet")
            }
        }
        coVerify(exactly = 0) { swaps.submitDepositTransaction(any(), any()) }
    }

    @Test
    fun revokedApprovalAfterReservationRecordsOnlyItsOwnRefusal() = runTest {
        var allowed = true
        lateinit var reserved: SwapFundingReservation
        coEvery { metadata.reserveSwapFunding(any()) } coAnswers {
            reserved = firstArg()
            allowed = false
            true
        }
        val funding = ProcessSwapTransactionUseCase(metadata, swaps)

        assertFailsWith<IllegalStateException> {
            funding.submitReviewedFunding(proposal, account, { allowed }) {
                error("A revoked approval reached submission")
            }
        }

        assertSame(account, reserved.account)
        assertSame(proposal, reserved.proposal)
        coVerify(exactly = 1) { metadata.markSwapFundingNotSubmitted(refEq(reserved)) }
        coVerify(exactly = 0) { swaps.submitDepositTransaction(any(), any()) }
    }

    @Test
    fun onlyDefinitiveRefusalAfterAdmissionClosesTheReservation() = runTest {
        val reservations = mutableListOf<SwapFundingReservation>()
        coEvery { metadata.reserveSwapFunding(capture(reservations)) } returns true
        val funding = ProcessSwapTransactionUseCase(metadata, swaps)
        for (missingAnchor in listOf(false, true)) {
            assertFailsWith<IllegalStateException> {
                funding.submitReviewedFunding(proposal, account, { true }) { admission ->
                    admission.beforeCreation()
                    if (missingAnchor) admission.onMissingAnchor()
                    error("creation failed")
                }
            }
        }
        coVerify(exactly = 0) { metadata.markSwapFundingNotSubmitted(refEq(reservations.first())) }
        coVerify(exactly = 1) { metadata.markSwapFundingNotSubmitted(refEq(reservations.last())) }
        coVerify(exactly = 0) { swaps.submitDepositTransaction(any(), any()) }
    }

    @Test
    fun walletCreatedTransactionWithoutBroadcastDoesNotNotifyProvider() = runTest {
        coEvery { metadata.reserveSwapFunding(any()) } returns true
        val funding = ProcessSwapTransactionUseCase(metadata, swaps).apply { notifications = backgroundScope }
        val unknown = SubmitResult.GrpcFailure(
            listOf("created"), reason = SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN
        )

        val result = funding.submitReviewedFunding(proposal, account, { true }) { admission ->
            kotlin.test.assertEquals(deadline, admission.guardedBy {}.submitDeadline)
            admission.beforeCreation()
            unknown
        }
        runCurrent()

        assertSame(unknown, result)
        coVerify(exactly = 0) { metadata.markSwapFundingNotSubmitted(any()) }
        coVerify(exactly = 0) { swaps.submitDepositTransaction(any(), any()) }
    }

    @Test
    fun providerNotificationOnlyContainsTransactionsHandedToTheBroadcaster() = runTest {
        coEvery { metadata.reserveSwapFunding(any()) } returns true
        val funding = ProcessSwapTransactionUseCase(metadata, swaps).apply { notifications = backgroundScope }
        val uncertain = SubmitResult.GrpcFailure(listOf("attempted", "created"))

        val result = funding.submitReviewedFunding(proposal, account, { true }) { admission ->
            kotlin.test.assertEquals(deadline, admission.guardedBy {}.submitDeadline)
            admission.beforeCreation()
            admission.beforeFirstSubmission()
            admission.onBroadcastAttempt("attempted")
            uncertain
        }
        runCurrent()

        assertSame(uncertain, result)
        coVerify(exactly = 1) { swaps.submitDepositTransaction("attempted", proposal) }
        coVerify(exactly = 0) { swaps.submitDepositTransaction("created", any()) }
    }

    @Test
    fun aFailedNotificationDoesNotDropLaterAttemptsAndEmptyIdsStayLocal() = runTest {
        coEvery { metadata.reserveSwapFunding(any()) } returns true
        coEvery { swaps.submitDepositTransaction("first", proposal) } throws IllegalStateException()
        val funding = ProcessSwapTransactionUseCase(metadata, swaps).apply { notifications = backgroundScope }
        val ids = listOf("first", "", "last")
        funding.submitReviewedFunding(proposal, account, { true }) { admission ->
            kotlin.test.assertEquals(deadline, admission.guardedBy {}.submitDeadline)
            admission.beforeCreation()
            admission.beforeFirstSubmission()
            ids.forEach { admission.onBroadcastAttempt(it) }
            SubmitResult.Success(ids)
        }
        runCurrent()
        coVerify(exactly = 1) { swaps.submitDepositTransaction("first", proposal) }
        coVerify(exactly = 1) { swaps.submitDepositTransaction("last", proposal) }
        coVerify(exactly = 0) { swaps.submitDepositTransaction("", any()) }
    }
}
