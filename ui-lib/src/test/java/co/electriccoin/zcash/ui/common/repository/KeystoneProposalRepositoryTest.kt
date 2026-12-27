package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ProposalDataSource
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TexUnsupportedOnKSException
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import cash.z.ecc.android.sdk.model.Pczt
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import com.sparrowwallet.hummingbird.UR
import io.mockk.every
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class KeystoneProposalRepositoryTest {
    private val accountDataSource = mockk<AccountDataSource>()
    private val proposalDataSource = mockk<ProposalDataSource>()

    private val sdk = mockk<KeystoneSDKProvider>()
    private val repository: KeystoneProposalRepository =
        KeystoneProposalRepositoryImpl(
            accountDataSource = accountDataSource,
            proposalDataSource = proposalDataSource,
            keystoneSDKProvider = sdk,
        )

    @Test
    fun cancellationDuringDecodingLeavesTheSameApprovalAvailableForRetry() = runBlocking {
        val account = EditAccountFixtures.zodl()
        val ur = mockk<UR>()
        val bytes = "keystone:fw_version".toByteArray() + byteArrayOf(3, 13, 0, 1)
        coEvery { proposalDataSource.addProofsToPczt(any()) } returns Pczt(byteArrayOf(2))
        repository.setMigrationSweepProposal(mockk(), Zatoshi(1))
        val proposal = requireNotNull(repository.transactionProposal.value)
        val approvals = repository.hardwarePayments
        approvals.prepare(proposal, account, Pczt(byteArrayOf(1)))
        val approval = approvals.approve(proposal, account, null) { true }
        val first = launch(start = CoroutineStart.LAZY) { repository.parsePCZT(ur, approval) { true } }
        every { sdk.parsePczt(ur) } answers {
            first.cancel()
            bytes
        }
        first.join()
        assertTrue(first.isCancelled)
        assertFalse(approvals.hasSignature(approval))
        every { sdk.parsePczt(ur) } returns bytes
        repository.parsePCZT(ur, approval) { true }
        assertTrue(approvals.hasSignature(approval))
    }

    @Test
    fun setMigrationSweepProposalPublishesAMigrationSweepTransactionProposal() {
        val proposal = mockk<Proposal>()
        val amount = Zatoshi(1234L)

        repository.setMigrationSweepProposal(proposal, amount)

        val stored = repository.transactionProposal.value
        assertEquals(MigrationSweepTransactionProposal(amount, proposal), stored)
    }

    /**
     * A multi-step PCZT rejection means "TEX is unsupported on Keystone" only when the proposal
     * actually pays a TEX address — the one flow where a multi-step proposal is the expected shape.
     */
    @Test
    fun aMultiStepPcztRejectionOfATexPaymentBecomesTexUnsupportedOnKeystone() =
        runBlocking {
            givenCurrentProposalPays(WalletAddress.Tex.new(RECIPIENT))
            coEvery { proposalDataSource.createPcztFromProposal(any(), any()) } throws
                PcztException.MultiStepProposalUnsupportedException()

            assertFailsWith<TexUnsupportedOnKSException> {
                repository.createPCZTFromProposal()
            }

            Unit
        }

    @Test
    fun aMultiStepPcztRejectionOfANonTexPaymentPropagatesUntouched() =
        runBlocking {
            givenCurrentProposalPays(WalletAddress.Unified.new(RECIPIENT))
            coEvery { proposalDataSource.createPcztFromProposal(any(), any()) } throws
                PcztException.MultiStepProposalUnsupportedException()

            assertFailsWith<PcztException.MultiStepProposalUnsupportedException> {
                repository.createPCZTFromProposal()
            }

            Unit
        }

    /**
     * Migration sweeps have no payment destination at all, so their multi-step rejection must never
     * be dressed up as a TEX error.
     */
    @Test
    fun aMultiStepPcztRejectionOfAMigrationSweepPropagatesUntouched() =
        runBlocking {
            repository.setMigrationSweepProposal(mockk<Proposal>(), Zatoshi(1234L))
            coEvery { accountDataSource.getSelectedAccount() } returns mockk(relaxed = true)
            coEvery { proposalDataSource.createPcztFromProposal(any(), any()) } throws
                PcztException.MultiStepProposalUnsupportedException()

            assertFailsWith<PcztException.MultiStepProposalUnsupportedException> {
                repository.createPCZTFromProposal()
            }

            Unit
        }

    private suspend fun givenCurrentProposalPays(destination: WalletAddress) {
        coEvery { accountDataSource.getSelectedAccount() } returns mockk(relaxed = true)
        coEvery { proposalDataSource.createProposal(any(), any()) } returns
            RegularTransactionProposal(
                destination = destination,
                amount = Zatoshi(1234L),
                memo = Memo(""),
                proposal = mockk<Proposal>()
            )
        repository.createProposal(
            ZecSend(
                destination = destination,
                amount = Zatoshi(1234L),
                memo = Memo(""),
                proposal = null
            )
        )
    }

    private companion object {
        const val RECIPIENT = "recipient"
    }
}
