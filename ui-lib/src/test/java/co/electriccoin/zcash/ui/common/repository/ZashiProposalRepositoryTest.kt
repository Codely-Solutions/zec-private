package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ExactInputSwapTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldingApproval
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ProcessSwapTransactionUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ZashiProposalRepositoryTest {
    private val proposals = mockk<ProposalDataSource>()
    private val keys = mockk<ZashiSpendingKeyDataSource>()
    private val metadata = mockk<MetadataRepository>(relaxed = true)
    private val repository = ZashiProposalRepositoryImpl(
        mockk<AccountDataSource>(), proposals, keys, ProcessSwapTransactionUseCase(metadata, mockk())
    )

    @Test
    fun migrationAdoptionReturnsTheExactReviewIdentityPublishedForAuthentication() {
        val sdkProposal = mockk<Proposal>()
        val adopted = repository.setMigrationSweepProposal(sdkProposal)

        assertSame(adopted, repository.transactionProposal.value)
        assertSame(sdkProposal, adopted.proposal)
    }

    @Test
    fun shieldingAdmitsOnlyItsOwnProposalAndPreservesAReplacementDraft() = runBlocking {
        val shield = ShieldTransactionProposal(mockk<Proposal>())
        val draft = RegularTransactionProposal(
            WalletAddress.Unified.new("synthetic-recipient"), Zatoshi(10), Memo(""), mockk<Proposal>()
        )
        repository.transactionProposal.value = draft
        val draftState = SubmitProposalState.Result(SubmitResult.Success(listOf("fixture")))
        repository.submitState.value = draftState

        assertFailsWith<IllegalStateException> { repository.submit(shield) }
        repository.clear(shield)

        assertSame(draft, repository.transactionProposal.value)
        assertSame(draftState, repository.submitState.value)
        coVerify(exactly = 0) { keys.getZashiSpendingKey() }
        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>(), any(), any()) }
    }

    @Test
    fun aLateShieldDoesNotReplaceTheOrdinaryDraftOrItsResult() = runBlocking {
        val account = EditAccountFixtures.zodl()
        val sdkProposal = mockk<Proposal>()
        val approval = ShieldingApproval(account) { true }
        val started = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<ShieldTransactionProposal>()
        coEvery { proposals.createShieldProposal(approval) } coAnswers {
            started.complete(Unit)
            ready.await()
        }
        val preparation = async { repository.createShieldProposal(approval) }
        started.await()
        val draft = RegularTransactionProposal(
            WalletAddress.Unified.new("synthetic-review"), Zatoshi(1), Memo(""), mockk<Proposal>()
        )
        repository.transactionProposal.value = draft
        val draftState = SubmitProposalState.Result(SubmitResult.Success(listOf("earlier-review")))
        repository.submitState.value = draftState
        ready.complete(ShieldTransactionProposal(sdkProposal))
        coEvery { keys.getZashiSpendingKey() } returns mockk()
        val outcome = SubmitResult.Success(listOf("isolated-shield"))
        coEvery { proposals.submitTransaction(sdkProposal, any<UnifiedSpendingKey>(), any(), any()) } coAnswers {
            arg<() -> Unit>(3).invoke()
            outcome
        }

        assertEquals(outcome, repository.submit(preparation.await()))
        assertSame(draft, repository.transactionProposal.value)
        assertSame(draftState, repository.submitState.value)
    }

    @Test
    fun aShieldWhoseOwnerChangesBeforeFirstSdkSubmissionCannotBroadcast() = runBlocking {
        val account = EditAccountFixtures.zodl()
        val sdkProposal = mockk<Proposal>()
        val key = mockk<UnifiedSpendingKey>()
        var current = true
        val approval = ShieldingApproval(account) { current }
        coEvery { proposals.createShieldProposal(approval) } returns ShieldTransactionProposal(sdkProposal)
        coEvery { keys.getZashiSpendingKey() } returns key
        var broadcast = false
        coEvery { proposals.submitTransaction(sdkProposal, key, any(), any()) } coAnswers {
            current = false
            arg<() -> Unit>(3).invoke()
            broadcast = true
            SubmitResult.Success(listOf("synthetic-tx"))
        }

        val shield = repository.createShieldProposal(approval)
        assertSame(approval, shield.approval)
        assertFailsWith<IllegalStateException> { repository.submit(shield) }
        assertFalse(broadcast)
        assertFalse(repository.isShieldSubmissionActive)
    }

    @Test
    fun cancellingTheShieldWaiterKeepsTheServerGuardUntilTheDetachedSubmissionEnds() = runBlocking {
        val approval = ShieldingApproval(EditAccountFixtures.zodl()) { true }
        val proposal = ShieldTransactionProposal(mockk<Proposal>(), approval = approval)
        val entered = CompletableDeferred<Unit>()
        val finish = CompletableDeferred<Unit>()
        coEvery { keys.getZashiSpendingKey() } returns mockk()
        coEvery { proposals.submitTransaction(proposal.proposal, any<UnifiedSpendingKey>(), any(), any()) } coAnswers {
            entered.complete(Unit)
            finish.await()
            SubmitResult.Success(listOf("synthetic-shield"))
        }

        val waiting = async { repository.submit(proposal) }
        try {
            withTimeout(5.seconds) { entered.await() }
            assertTrue(repository.isShieldSubmissionActive)
            waiting.cancelAndJoin()
            assertTrue(repository.isShieldSubmissionActive)
        } finally {
            finish.complete(Unit)
        }
        withTimeout(5.seconds) {
            while (repository.isShieldSubmissionActive) {
                delay(10)
            }
        }
        assertEquals(null, repository.transactionProposal.value)
        assertEquals(null, repository.submitState.value)
    }

    @Test
    fun quoteExpiringDuringSpendingKeyAcquisitionCannotBroadcast() = runBlocking {
        var currentDeadline = Instant.parse("2100-01-01T00:00:00Z")
        val quote = object : SwapQuote by quote() {
            override val deadline: Instant get() = currentDeadline
        }
        val reviewed = ExactInputSwapTransactionProposal(
            WalletAddress.Unified.new("synthetic-deposit"), Zatoshi(100000000), Memo(""),
            mockk<Proposal>(), quote, mockk(),
        )
        repository.transactionProposal.value = reviewed
        coEvery { keys.getZashiSpendingKey() } answers {
            currentDeadline = Instant.parse("2000-01-01T00:00:00Z")
            mockk<UnifiedSpendingKey>()
        }

        val error = assertFailsWith<IllegalStateException> {
            repository.submit(reviewed, SwapQuoteData.Success(reviewed.quote))
        }

        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>(), any(), any()) }
        val result = assertIs<SubmitProposalState.Result>(repository.submitState.value)
        val recorded = assertIs<IllegalStateException>(assertIs<SubmitResult.Error>(result.submitResult).cause)
        assertEquals(error.message, recorded.message)
    }

    @Test
    fun nativeSendStillSubmitsWithoutSwapValidation() = runBlocking {
        val proposal = mockk<Proposal>()
        val key = mockk<UnifiedSpendingKey>()
        val expected = SubmitResult.Success(listOf("synthetic-tx"))
        repository.transactionProposal.value = RegularTransactionProposal(
            WalletAddress.Unified.new("synthetic-recipient"), Zatoshi(1), Memo(""), proposal
        )
        coEvery { keys.getZashiSpendingKey() } returns key
        coEvery { proposals.submitTransaction(proposal, key, any(), any()) } returns expected

        assertEquals(expected, repository.submit())
        coVerify(exactly = 1) { proposals.submitTransaction(proposal, key, any(), any()) }
    }

    @Test
    fun reviewedSwapCannotSubmitAReplacementFromTheRepository() = runBlocking {
        val reviewed = ExactInputSwapTransactionProposal(
            WalletAddress.Unified.new("synthetic-deposit"), Zatoshi(100000000), Memo(""),
            mockk<Proposal>(), quote(), mockk(),
        )
        repository.transactionProposal.value = RegularTransactionProposal(
            WalletAddress.Unified.new("synthetic-recipient"), Zatoshi(1), Memo(""), mockk<Proposal>()
        )

        assertFailsWith<IllegalStateException> {
            repository.submit(reviewed, SwapQuoteData.Success(reviewed.quote))
        }

        coVerify(exactly = 0) { keys.getZashiSpendingKey() }
        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>(), any(), any()) }
    }

    @Test
    fun durableTrackingCompletesBeforeTheSdkCanFundTheReview() = runBlocking {
        val key = mockk<UnifiedSpendingKey>()
        val reviewed = swapProposal()
        val expected = SubmitResult.Success(listOf("synthetic-tx"))
        repository.transactionProposal.value = reviewed
        coEvery { keys.getZashiSpendingKey() } returns key
        coEvery { metadata.getSwapMetadata(any(), any(), walletWriteToken = any()) } returns null
        coEvery {
            metadata.markTxAsSwap(
                any(), any(), any(), any(), any(), any(), any(), any(), any(),
                account = any(), walletWriteToken = 0L, reservationCreatedAt = ofType<java.time.Instant>(),
            )
        } returns true
        coEvery { proposals.submitTransaction(reviewed.proposal, key, any(), any()) } returns expected

        assertEquals(expected, repository.submit(reviewed, SwapQuoteData.Success(reviewed.quote)))

        coVerifyOrder {
            metadata.markTxAsSwap(
                any(), any(), any(), any(), any(), any(), any(), any(), any(),
                account = any(), walletWriteToken = 0L, reservationCreatedAt = ofType<java.time.Instant>(),
            )
            proposals.submitTransaction(reviewed.proposal, key, any(), any())
        }
    }

    @Test
    fun replacementDuringDurableTrackingCannotReachTheSdkSubmission() = runBlocking {
        val reviewed = swapProposal()
        repository.transactionProposal.value = reviewed
        coEvery { keys.getZashiSpendingKey() } returns mockk()
        coEvery { metadata.getSwapMetadata(any(), any(), walletWriteToken = any()) } returns null
        val trackingStarted = CompletableDeferred<Unit>()
        val finishTracking = CompletableDeferred<Unit>()
        coEvery {
            metadata.markTxAsSwap(
                any(), any(), any(), any(), any(), any(), any(), any(), any(),
                account = any(), walletWriteToken = 0L, reservationCreatedAt = ofType<java.time.Instant>(),
            )
        } coAnswers {
            trackingStarted.complete(Unit)
            finishTracking.await()
            true
        }

        val approval = async {
            assertFailsWith<IllegalStateException> {
                repository.submit(reviewed, SwapQuoteData.Success(reviewed.quote))
            }
        }
        try {
            withTimeout(5.seconds) { trackingStarted.await() }
            repository.transactionProposal.value = swapProposal()
        } finally {
            finishTracking.complete(Unit)
        }
        approval.await()

        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>(), any(), any()) }
    }

    private suspend fun swapProposal() = ExactInputSwapTransactionProposal(
        WalletAddress.Unified.new("synthetic-deposit"),
        Zatoshi(100000000),
        Memo(""),
        mockk<Proposal> { every { totalFeeRequired() } returns Zatoshi(1000) },
        quote(),
        mockk(),
    )

    private fun quote() = FakeSwapQuote(
        originAsset = SwapAssetTestFixture.zecAsset(),
        destinationAsset = SwapAssetTestFixture.asset(),
        mode = SwapMode.EXACT_INPUT,
        amountIn = BigDecimal("100000000"),
        amountInFormatted = BigDecimal.ONE,
        amountOutFormatted = BigDecimal.ONE,
        depositAddress = "synthetic-deposit",
        destinationAddress = "synthetic-destination",
        refundAddress = "synthetic-refund"
    )
}
