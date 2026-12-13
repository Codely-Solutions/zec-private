package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.HardwareProposalBinding
import co.electriccoin.zcash.ui.common.repository.MissingKeystoneSigningPreparation
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.fixture.Zip321MemoFixture
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeout
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Instant

/**
 * The proposal failure mapping the app relies on: since MOB-1723 the SDK reports an
 * insufficient-funds proposal failure and a PCZT-unsupported (TEX) proposal as dedicated types, so
 * this layer maps purely by type - no error-message matching anywhere.
 */
class ProposalDataSourceTest {
    private val account =
        mockk<ZodlAccount> {
            every { sdkAccount } returns mockk(relaxed = true)
            every { isSpendable } returns true
        }

    @Test
    fun shieldingCannotProposeAfterItsBalanceStopsQualifyingDuringSdkLookup() = runBlocking {
        val synchronizer = mockk<Synchronizer>()
        var eligible = true
        val source = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } coAnswers {
                    eligible = false
                    synchronizer
                }
            },
            lightWalletEndpointProvider = mockk(),
            walletServerSelectionProvider = mockk(),
        )
        val approval = ShieldingApproval(account, hasShieldableBalance = { eligible }) { true }
        assertTrue(approval.isReadyToPropose())

        assertFailsWith<TransactionProposalNotCreatedException> { source.createShieldProposal(approval) }

        coVerify(exactly = 0) { synchronizer.proposeShielding(any(), any(), any(), any()) }
    }

    @Test
    fun hardwareShieldDoesNotPrepareAProposalOnAReplacementSynchronizer() = runBlocking {
        val replacement = mockk<Synchronizer>()
        var original = true
        val source = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } coAnswers {
                    original = false
                    replacement
                }
            },
            lightWalletEndpointProvider = mockk(),
            walletServerSelectionProvider = mockk(),
        )
        val approval = ShieldingApproval(account, hasShieldableBalance = { true }) { original }

        assertFailsWith<IllegalStateException> {
            source.createPcztFromProposal(account, mockk(), approval::requireCurrent)
        }

        coVerify(exactly = 0) { replacement.createPcztFromProposal(any(), any()) }
    }

    @Test
    fun detachedHardwareProofChecksItsOwnerAfterTheSuspendedSdkLookup() = runBlocking {
        val reached = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val replacement = mockk<Synchronizer>()
        val source = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } coAnswers {
                    reached.complete(Unit)
                    resume.await()
                    replacement
                }
            },
            lightWalletEndpointProvider = mockk(),
            walletServerSelectionProvider = mockk(),
        )
        var original = true
        val approval = ShieldingApproval(account, hasShieldableBalance = { true }) { original }
        val proposal = ShieldTransactionProposal(mockk(), approval)
        val binding = HardwareProposalBinding()
        val prepared = binding.prepare(proposal, Pczt(byteArrayOf(1)))

        withTimeout(5_000) {
            val proofs = prepared.startProofs(this) { pczt ->
                source.addProofsToPczt(pczt) { binding.requireProofOwner(prepared, proposal) }
            }
            reached.await()
            original = false
            resume.complete(Unit)
            assertFailsWith<IllegalStateException> { prepared.awaitProofs() }
            proofs.join()
        }

        coVerify(exactly = 0) { replacement.addProofsToPczt(any()) }
    }

    @Test
    fun elapsedSwapApprovalCannotReachHardwareSigningOrAcceptASignature() {
        val wall = Instant.parse("2099-12-31T23:59:59Z")
        val clock = object : kotlin.time.Clock { override fun now() = wall }
        var elapsed = 50L
        val reviewed = mockk<SwapQuote> {
            every { deadline } returns Instant.parse("2100-01-01T00:00:00Z")
        }
        val proposal = mockk<ExactInputSwapTransactionProposal> {
            every { quote } returns reviewed
        }
        val publication = SwapQuoteData.Success(reviewed, fundingClock = clock, elapsedRealtime = { elapsed })
        val binding = HardwareProposalBinding()
        val prepared = binding.prepare(proposal, Pczt(byteArrayOf(1)))
        binding.approve(proposal, proposal, publication)
        assertSame(prepared, binding.getApprovedForSigning(proposal))

        elapsed = 1_050L
        assertNull(binding.getApprovedForSigning(proposal))
        assertSame(prepared, binding.getApproved(proposal))
        assertFailsWith<MissingKeystoneSigningPreparation> {
            binding.acceptSignature(proposal, prepared, Pczt(byteArrayOf(2))) { true }
        }
        assertNull(prepared.signatures)
        assertSame(prepared, binding.getPrepared(proposal))
    }

    @Test
    fun multipleZip321PaymentsAreRejectedBeforeSdkProposal() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val uri = "zcash:$ZIP321_RECIPIENT?amount=0.001&address.1=$ZIP321_RECIPIENT&amount.1=0.002"

            val thrown =
                assertFailsWith<UnsupportedZip321PaymentCountException> {
                    dataSource(synchronizer).createZip321Proposal(account, uri)
                }

            assertEquals("ZIP321 requests must contain exactly one payment", thrown.message)
            coVerify(exactly = 0) { synchronizer.validateAddress(any()) }
            coVerify(exactly = 0) { synchronizer.proposeFulfillingPaymentUri(any(), any()) }
        }

    @Test
    fun singleZip321PaymentReachesSdkWithTheOriginalUri() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val uri = "zcash:$ZIP321_RECIPIENT?amount=0.001"
            val sdkException = IllegalStateException("proposal sentinel")
            val sdkAccount = account.sdkAccount
            coEvery { synchronizer.validateAddress(ZIP321_RECIPIENT) } returns AddressType.Transparent
            coEvery { synchronizer.proposeFulfillingPaymentUri(sdkAccount, uri) } throws sdkException

            val thrown =
                assertFailsWith<TransactionProposalNotCreatedException> {
                    dataSource(synchronizer).createZip321Proposal(account, uri)
                }

            assertSame(sdkException, thrown.cause)
            coVerify(exactly = 1) { synchronizer.proposeFulfillingPaymentUri(sdkAccount, uri) }
        }

    @Test
    fun zip321ProposalsPreserveTheOriginalMemoBytesAndExposeOnlyStrictTextForReview() = runBlocking {
        val fixture = Zip321MemoFixture
        val sdkAccount = account.sdkAccount
        val sdkProposal = mockk<Proposal>()
        val synchronizer = mockk<Synchronizer> {
            coEvery { validateAddress(fixture.RECIPIENT) } returns AddressType.Shielded
            coEvery { proposeFulfillingPaymentUri(sdkAccount, any()) } returns sdkProposal
        }
        val dataSource = dataSource(synchronizer)
        val cases = listOf(
            MemoCase(null, ""),
            MemoCase(fixture.TEXT.encodeToByteArray(), fixture.TEXT),
            MemoCase(fixture.TEXT.encodeToByteArray().copyOf(512), fixture.TEXT),
            MemoCase(byteArrayOf(0xf6.toByte()).copyOf(512), ""),
            MemoCase(fixture.binary, null),
            MemoCase(fixture.invalidUtf8, null),
            MemoCase(byteArrayOf(0xf5.toByte(), 1), null),
            MemoCase(byteArrayOf(0xf7.toByte()), null),
            MemoCase(byteArrayOf(0xf6.toByte(), 1), null),
        )
        for (case in cases) {
            val uri = fixture.uri(case.bytes)
            val proposal = dataSource.createZip321Proposal(account, uri)
            assertSame(sdkProposal, proposal.proposal)
            assertEquals(case.text.orEmpty(), proposal.memo.value)
            assertEquals(case.bytes?.size?.takeIf { case.text == null }, proposal.binaryMemoByteCount)
            coVerify(exactly = 1) { synchronizer.proposeFulfillingPaymentUri(sdkAccount, uri) }
        }
    }

    @Test
    fun anExplicitEmptyMemoIsRejectedByThePinnedUriParserBeforeTheSdk() = runBlocking {
        val synchronizer = mockk<Synchronizer>()
        assertFailsWith<TransactionProposalNotCreatedException> {
            dataSource(synchronizer).createZip321Proposal(account, Zip321MemoFixture.uri(byteArrayOf()))
        }
        coVerify(exactly = 0) { synchronizer.proposeFulfillingPaymentUri(any(), any()) }
    }

    @Test
    fun sdkInsufficientFundsBecomesTheAppInsufficientFundsException() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val sdkException = TransactionEncoderException.InsufficientFundsException(RuntimeException("raw"))
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } throws sdkException

            val thrown =
                assertFailsWith<InsufficientFundsException> {
                    dataSource(synchronizer).createProposal(account, send())
                }

            assertTrue(thrown.causeChain().any { it === sdkException })
        }

    @Test
    fun anUnmatchedProposalFailureBecomesTransactionProposalNotCreated() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val sdkException = TransactionEncoderException.ProposalFromParametersException(RuntimeException("raw"))
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } throws sdkException

            val thrown =
                assertFailsWith<TransactionProposalNotCreatedException> {
                    dataSource(synchronizer).createProposal(account, send())
                }

            assertSame(sdkException, thrown.cause)
        }

    @Test
    fun anArbitraryFailureBecomesTransactionProposalNotCreated() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val raw = RuntimeException("anything")
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } throws raw

            val thrown =
                assertFailsWith<TransactionProposalNotCreatedException> {
                    dataSource(synchronizer).createProposal(account, send())
                }

            assertSame(raw, thrown.cause)
        }

    @Test
    fun anAlreadyMappedFailureIsRethrownWithoutDoubleWrapping() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val alreadyMapped = TransactionProposalNotCreatedException(IllegalArgumentException("Invalid ZIP321 URI"))
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } throws alreadyMapped

            val thrown =
                assertFailsWith<TransactionProposalNotCreatedException> {
                    dataSource(synchronizer).createProposal(account, send())
                }

            assertSame(alreadyMapped, thrown)
        }

    /**
     * The multi-step rejection must reach the caller untouched: only
     * [co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository] knows whether the
     * proposal pays a TEX address and may therefore remap it to [TexUnsupportedOnKSException].
     */
    @Test
    fun aMultiStepProposalFailurePropagatesUntouched() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val sdkException = PcztException.MultiStepProposalUnsupportedException()
            coEvery { synchronizer.createPcztFromProposal(any(), any()) } throws sdkException

            val thrown =
                assertFailsWith<PcztException.MultiStepProposalUnsupportedException> {
                    dataSource(synchronizer).createPcztFromProposal(account, mockk<Proposal>())
                }

            assertTrue(thrown.causeChain().any { it === sdkException })
        }

    @Test
    fun anyOtherPcztFailurePropagatesUntouched() =
        runBlocking {
            val synchronizer = mockk<Synchronizer>()
            val raw = RuntimeException("PCZT creation failed")
            coEvery { synchronizer.createPcztFromProposal(any(), any()) } throws raw

            val thrown =
                assertFailsWith<RuntimeException> {
                    dataSource(synchronizer).createPcztFromProposal(account, mockk<Proposal>())
                }

            assertTrue(thrown.causeChain().any { it === raw })
        }

    /**
     * The exception a coroutine hands back can be a stack-trace-recovered copy rather than the very
     * instance that was thrown, so identity is asserted against the whole cause chain.
     */
    private fun Throwable.causeChain(): Sequence<Throwable> = generateSequence(this) { it.cause }

    private data class MemoCase(val bytes: ByteArray?, val text: String?)

    private fun dataSource(synchronizer: Synchronizer): ProposalDataSource =
        ProposalDataSourceImpl(
            synchronizerProvider = mockk { coEvery { getSynchronizer() } returns synchronizer },
            lightWalletEndpointProvider = mockk(),
            walletServerSelectionProvider = mockk()
        )

    private suspend fun send(): ZecSend =
        ZecSend(
            destination = WalletAddress.Unified.new(RECIPIENT),
            amount = Zatoshi(AMOUNT),
            memo = Memo(""),
            proposal = null
        )

    private companion object {
        const val ZIP321_RECIPIENT = "t1Rv4exT7bqhZqi2j7xz8bUHDMxwosrjADU"
        const val RECIPIENT = "recipient"
        const val AMOUNT = 100_000L
    }
}
