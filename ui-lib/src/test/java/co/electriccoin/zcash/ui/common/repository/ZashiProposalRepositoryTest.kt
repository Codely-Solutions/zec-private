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
import co.electriccoin.zcash.ui.common.datasource.ZashiSpendingKeyDataSource
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.datasource.ApprovedSdkPayment
import co.electriccoin.zcash.ui.common.datasource.PaymentSubmissionAdmission
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.time.Instant

class ZashiProposalRepositoryTest {
    private val proposals = mockk<ProposalDataSource>()
    private val keys = mockk<ZashiSpendingKeyDataSource>()
    private val repository = ZashiProposalRepositoryImpl(mockk<AccountDataSource>(), proposals, keys)

    @Test
    fun shieldingIgnoresConcurrentSendAndRechecksOwnerThroughBroadcast() = runBlocking {
        val account = mockk<ZodlAccount>()
        val other = mockk<RegularTransactionProposal>()
        val shield = ShieldTransactionProposal(mockk<Proposal>())
        val key = mockk<UnifiedSpendingKey>()
        var active = true
        coEvery { proposals.createShieldProposal(account) } returns shield
        coEvery { keys.getZashiSpendingKey() } answers {
            repository.transactionProposal.value = other
            key
        }
        coEvery { proposals.submitApprovedTransaction(any(), any()) } answers {
            val payment = firstArg<ApprovedSdkPayment.Software>()
            assertEquals(true, repository.isShielding)
            assertSame(shield.proposal, payment.proposal)
            assertSame(key, payment.spendingKey)
            val admission = secondArg<PaymentSubmissionAdmission>()
            admission.beforeCreation()
            active = false
            assertFailsWith<IllegalStateException> { admission.beforeCreation() }
            assertFailsWith<IllegalStateException> { admission.beforeFirstSubmission() }
            SubmitResult.Success(listOf("shield"))
        }
        repository.submitShield(account) { active }
        assertEquals(false, repository.isShielding)
        assertSame(other, repository.transactionProposal.value)
        assertEquals(null, repository.submitState.value)
        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>()) }
    }

    @Test
    fun revokedShieldCannotReachKeyOrSubmit() = runBlocking {
        val account = mockk<ZodlAccount>()
        var active = true
        coEvery { proposals.createShieldProposal(account) } answers {
            assertEquals(true, repository.isShielding)
            active = false
            ShieldTransactionProposal(mockk<Proposal>())
        }
        assertFailsWith<IllegalStateException> { repository.submitShield(account) { active } }
        assertEquals(false, repository.isShielding)
        coVerify(exactly = 0) { keys.getZashiSpendingKey() }
        coVerify(exactly = 0) { proposals.submitApprovedTransaction(any(), any()) }
    }

    @Test
    fun quoteExpiringDuringSpendingKeyAcquisitionCannotBroadcast() = runBlocking {
        var currentDeadline = Instant.parse("2100-01-01T00:00:00Z")
        val quote = object : SwapQuote by quote() {
            override val deadline: Instant get() = currentDeadline
        }
        repository.transactionProposal.value = ExactInputSwapTransactionProposal(
            WalletAddress.Unified.new("synthetic-deposit"), Zatoshi(100000000), Memo(""), mockk<Proposal>(), quote
        )
        coEvery { keys.getZashiSpendingKey() } answers {
            currentDeadline = Instant.parse("2000-01-01T00:00:00Z")
            mockk<UnifiedSpendingKey>()
        }

        val error = assertFailsWith<IllegalArgumentException> { repository.submit() }

        coVerify(exactly = 0) { proposals.submitTransaction(any<Proposal>(), any<UnifiedSpendingKey>()) }
        val result = assertIs<SubmitProposalState.Result>(repository.submitState.value)
        assertSame(error, assertIs<SubmitResult.Error>(result.submitResult).cause)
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
        coEvery { proposals.submitTransaction(proposal, key) } returns expected

        assertEquals(expected, repository.submit())
        coVerify(exactly = 1) { proposals.submitTransaction(proposal, key) }
    }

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
