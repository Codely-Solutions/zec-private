package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.exception.PcztException
import cash.z.ecc.android.sdk.exception.TransactionEncoderException
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass
import cash.z.wallet.sdk.internal.ffi.ProposalOuterClass.ValuePool
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import co.electriccoin.zcash.ui.screen.reviewtransaction.publicPaymentNotice
import org.junit.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertSame
import kotlin.test.assertTrue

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
    fun refusedRelayStopsBeforePaymentCreationWithoutUsingAutomaticServers() = runBlocking {
        val refused = LightWalletEndpoint("ohttp.zec-private.invalid", 443, true)
        val direct = LightWalletEndpoint("direct.example", 443, true)
        val sync = mockk<Synchronizer>()
        val source = ProposalDataSourceImpl(
            synchronizerProvider = mockk { coEvery { getSynchronizer() } returns sync },
            lightWalletEndpointProvider = mockk { every { getEndpoints() } returns listOf(direct) },
            isServerSelectionAutomaticProvider = mockk { coEvery { get() } returns true },
            persistableWalletProvider = mockk {
                coEvery { requirePersistableWallet() } returns mockk { every { endpoint } returns refused }
            },
        )
        assertTrue(source.getSubmissionEndpoints().isEmpty())
        val payment = ApprovedSdkPayment.Software(mockk(), PaymentSigner(mockk(), { true }) { byteArrayOf(1) })
        val approved = assertFailsWith<IllegalStateException> {
            source.submitApprovedTransaction(payment, PaymentSubmissionAdmission({}, {}))
        }
        assertEquals("No submission endpoint is available", approved.message)
        io.mockk.verify(exactly = 0) { sync.broadcaster }
    }

    @Test
    fun submissionCannotCombineTheOldEndpointWithTheNewSelectionMode() = runBlocking {
        val writes = WalletWriteAccess()
        val old = LightWalletEndpoint(host = "old.example", port = 443, isSecure = true)
        val pinned = LightWalletEndpoint(host = "pinned.example", port = 443, isSecure = true)
        val servers = listOf(old, pinned)
        val resumeRead = CompletableDeferred<Unit>()
        var storedEndpoint = old
        var automatic = true
        val source = ProposalDataSourceImpl(
            synchronizerProvider = mockk(),
            lightWalletEndpointProvider = mockk { every { getEndpoints() } returns servers },
            isServerSelectionAutomaticProvider = mockk { coEvery { get() } answers { automatic } },
            persistableWalletProvider = mockk {
                coEvery { requirePersistableWallet() } coAnswers {
                    val captured = storedEndpoint
                    resumeRead.await()
                    mockk { every { endpoint } returns captured }
                }
            },
            walletWriteAccess = writes,
        )
        val reading = async(start = CoroutineStart.UNDISPATCHED) { source.getSubmissionEndpoints() }
        val pinning = async(start = CoroutineStart.UNDISPATCHED) {
            writes.write(writes.token()) {
                storedEndpoint = pinned
                automatic = false
            }
        }
        resumeRead.complete(Unit)
        assertEquals(servers, reading.await())
        pinning.await()
        assertEquals(listOf(pinned), source.getSubmissionEndpoints())
    }

    @Test
    fun saplingPaymentsAndChangeRejectMixedInputsBeforeReview() = runBlocking {
        val synchronizer = mockk<Synchronizer>()
        val source = dataSource(synchronizer)
        for (pool in listOf(ValuePool.Orchard, ValuePool.Ironwood, ValuePool.Transparent)) {
            val proposal = poolProposal(pool, ValuePool.Sapling, ValuePool.Orchard)
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } returns proposal
            val error = assertFailsWith<TransactionProposalNotCreatedException> {
                source.createProposal(account, send())
            }
            assertEquals("Sapling outputs require Sapling inputs only", error.cause?.message)
        }
        val uri = "zcash:$ZIP321_RECIPIENT?amount=0.001"
        val mixedChange = poolProposal(ValuePool.Orchard, ValuePool.Transparent, ValuePool.Sapling)
        coEvery { synchronizer.validateAddress(ZIP321_RECIPIENT) } returns AddressType.Transparent
        coEvery { synchronizer.proposeFulfillingPaymentUri(any(), uri) } returns mixedChange
        val error = assertFailsWith<TransactionProposalNotCreatedException> {
            source.createZip321Proposal(account, uri)
        }
        assertEquals("Sapling outputs require Sapling inputs only", error.cause?.message)
    }

    @Test
    fun saplingOnlySpendsAndMixedSpendsWithoutSaplingOutputsRemainAvailable() = runBlocking {
        val synchronizer = mockk<Synchronizer>()
        val source = dataSource(synchronizer)
        for (pool in listOf(ValuePool.Sapling, ValuePool.Orchard)) {
            val proposal = poolProposal(pool, pool, pool)
            coEvery { synchronizer.proposeTransfer(any(), any(), any(), any()) } returns proposal
            assertSame(proposal, source.createProposal(account, send()).proposal)
        }
    }

    @Test
    fun reviewNoticesFollowPaymentOutputsAndIgnorePublicChange() = runBlocking {
        val recipient = WalletAddress.Unified.new(RECIPIENT)
        val public = poolProposal(ValuePool.Orchard, ValuePool.Transparent, ValuePool.Orchard)
        val shielded = poolProposal(ValuePool.Transparent, ValuePool.Orchard, ValuePool.Transparent)
        val regular = RegularTransactionProposal(recipient, Zatoshi(100L), Memo(""), public)
        val request = Zip321TransactionProposal(recipient, regular.amount, regular.memo, public)
        assertEquals(false, regular.publicPaymentNotice()?.postQuantum)
        assertEquals(false, request.publicPaymentNotice()?.postQuantum)
        assertEquals(null, regular.copy(proposal = shielded).publicPaymentNotice())
        assertEquals(null, request.copy(proposal = shielded).publicPaymentNotice())
        val pq = regular.copy(destination = WalletAddress.TPQ.new(RECIPIENT))
        assertEquals(true, pq.publicPaymentNotice()?.postQuantum)
    }

    @Test
    fun maxRequiresTheDisplayedShieldedBalanceIncludingFee() {
        val available = Zatoshi(100_000L)
        val net = Zatoshi(90_000L)
        fun proposal(input: ValuePool): Proposal {
            val result = poolProposal(input, ValuePool.Orchard, ValuePool.Orchard)
            every { result.totalFeeRequired() } returns Zatoshi(10_000L)
            return result
        }
        val valid = proposal(ValuePool.Ironwood)
        valid.requireShieldedMax(available, net)
        assertFailsWith<IllegalArgumentException> { valid.requireShieldedMax(Zatoshi(99_999L), net) }
        assertFailsWith<IllegalArgumentException> { valid.requireShieldedMax(Zatoshi(100_001L), net) }
        assertFailsWith<IllegalArgumentException> {
            proposal(ValuePool.Transparent).requireShieldedMax(available, net)
        }
    }

    @Test
    fun maxCannotUseDonationHardwareOrExpiredOrigins() = runBlocking {
        val source = mockk<ProposalDataSource>()
        fun max(address: String) = PaymentDraft.ShieldedMax(address, "", mockk())
        val signer = PaymentDraftOwner(account, "send") { true }
        val hardware = PaymentDraftOwner(mockk<co.electriccoin.zcash.ui.common.model.LedgerAccount>(), "send") { true }
        val expired = PaymentDraftOwner(account, "send") { false }
        val donation = co.electriccoin.zcash.ui.common.model.zcash.DonationPolicy.RECIPIENT
        assertFailsWith<IllegalArgumentException> { source.preparePayment(signer, max(donation)) }
        assertFailsWith<IllegalArgumentException> { source.preparePayment(hardware, max(RECIPIENT)) }
        assertFailsWith<kotlinx.coroutines.CancellationException> { source.preparePayment(expired, max(RECIPIENT)) }
        coVerify(exactly = 0) { source.createShieldedMax(any(), any()) }
    }

    @Test
    fun proposalCancellationIsNotAnInvalidPayment() = runBlocking {
        val sdk = mockk<Synchronizer>()
        val source = dataSource(sdk)
        coEvery { sdk.validateAddress(RECIPIENT) } throws kotlinx.coroutines.CancellationException("closed")
        assertFailsWith<kotlinx.coroutines.CancellationException> { source.createProposal(account, send()) }
        Unit
    }

    private fun poolProposal(secondInput: ValuePool, payment: ValuePool, change: ValuePool): Proposal {
        fun input(pool: ValuePool) = ProposalOuterClass.ProposedInput.newBuilder().setReceivedOutput(
            ProposalOuterClass.ReceivedOutput.newBuilder().setValuePool(pool).setValue(50_000L)
        )
        val step = ProposalOuterClass.ProposalStep.newBuilder()
            .addInputs(input(ValuePool.Sapling))
            .addInputs(input(secondInput))
            .addPaymentOutputPools(ProposalOuterClass.PaymentOutputPool.newBuilder().setValuePool(payment))
            .setBalance(
                ProposalOuterClass.TransactionBalance.newBuilder()
                    .addProposedChange(ProposalOuterClass.ChangeValue.newBuilder().setValuePool(change))
            )
        val bytes = ProposalOuterClass.Proposal.newBuilder().addSteps(step).build().toByteArray()
        return mockk { every { toByteArray() } returns bytes }
    }

    @Test
    fun approvedPaymentPreservesTheTransactionUntilTheSdkResolvesAnEndpointRefusal() = runBlocking {
        val target = LightWalletEndpoint(host = "test.example", port = 443, isSecure = true)
        val proposal = mockk<Proposal>()
        val payment = ApprovedSdkPayment.Software(proposal, PaymentSigner(mockk(), { true }) { byteArrayOf(1) })
        val id = FirstClassByteArray(byteArrayOf(1))
        val transaction = CreatedTransaction(txId = id, raw = FirstClassByteArray(byteArrayOf(2)), expiryHeight = null)
        val synchronizer = mockk<Synchronizer>()
        every { synchronizer.broadcaster } returns mockk {
            coEvery { createProposedTransactions(proposal, any(), any()) } returns listOf(transaction)
            coEvery { submit(transaction, target) } returns TransactionSubmitResult.Failure(
                txId = id,
                grpcError = false,
                code = 27,
                description = "test rejection",
            )
        }
        val dataSource = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } returns synchronizer
                every { isCurrentSynchronizer(synchronizer) } returns true
            },
            lightWalletEndpointProvider = mockk { every { getEndpoints() } returns listOf(target) },
            isServerSelectionAutomaticProvider = mockk { coEvery { get() } returns false },
            persistableWalletProvider = mockk {
                coEvery { requirePersistableWallet() } returns mockk { every { endpoint } returns target }
            },
        )

        val result = dataSource.submitApprovedTransaction(payment, PaymentSubmissionAdmission({}, {}))

        val pending = assertIs<SubmitResult.GrpcFailure>(result)
        assertEquals(listOf(TransactionSubmitResult.NotAttempted(id).txIdString()), pending.txIds)
        assertEquals(null, pending.reason)
        assertEquals(null, pending.description)
        val broadcaster = synchronizer.broadcaster
        coVerify(exactly = 1) { broadcaster.submit(transaction, target) }
    }

    private class ApprovedPayment {
        val target = LightWalletEndpoint(host = "test.example", port = 443, isSecure = true)
        val proposal = mockk<Proposal>()
        val payment = ApprovedSdkPayment.Software(proposal, PaymentSigner(mockk(), { true }) { byteArrayOf(1) })
        val id = FirstClassByteArray(byteArrayOf(1))
        val transaction = CreatedTransaction(txId = id, raw = FirstClassByteArray(byteArrayOf(2)), expiryHeight = null)
        val engine = mockk<SdkSynchronizer>(relaxUnitFun = true)
        val dataSource = ProposalDataSourceImpl(
            synchronizerProvider = mockk {
                coEvery { getSynchronizer() } returns engine
                every { isCurrentSynchronizer(engine) } returns true
            },
            lightWalletEndpointProvider = mockk { every { getEndpoints() } returns listOf(target) },
            isServerSelectionAutomaticProvider = mockk { coEvery { get() } returns false },
            persistableWalletProvider = mockk {
                coEvery { requirePersistableWallet() } returns mockk { every { endpoint } returns target }
            },
        )

        val broadcaster = mockk<cash.z.ecc.android.sdk.Broadcaster>()

        init {
            every { engine.broadcaster } returns broadcaster
            coEvery { broadcaster.createProposedTransactions(proposal, any(), any()) } returns listOf(transaction)
            coEvery { broadcaster.submit(transaction, target) } returns TransactionSubmitResult.Success(id)
        }
    }

    @Test
    fun hardwarePaymentKeepsTheOriginalSwapDeadlineAtCreation() = runBlocking {
        with(ApprovedPayment()) {
            val deadline = kotlin.time.Instant.fromEpochSeconds(2_000_000_000)
            val proofs = cash.z.ecc.android.sdk.model.Pczt(byteArrayOf(1))
            val signature = cash.z.ecc.android.sdk.model.Pczt(byteArrayOf(2))
            coEvery {
                broadcaster.createTransactionFromPczt(proofs, signature, submitDeadline = deadline)
            } returns listOf(transaction)
            val result = dataSource.submitApprovedTransaction(
                ApprovedSdkPayment.Hardware(proofs, signature),
                PaymentSubmissionAdmission({}, {}, submitDeadline = deadline),
            )
            assertIs<SubmitResult.Success>(result)
            Unit
        }
    }

    @Test
    fun revokedApprovalRefreshesCreatedTransactionWithoutBroadcasting() = runBlocking {
        with(ApprovedPayment()) {
            val admission = PaymentSubmissionAdmission({}, { error("Locked") })
            val result = dataSource.submitApprovedTransaction(payment, admission)
            val pending = assertIs<SubmitResult.GrpcFailure>(result)
            assertEquals(listOf(TransactionSubmitResult.NotAttempted(id).txIdString()), pending.txIds)
            coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
            coVerify(exactly = 1) { engine.refreshTransactions() }
            coVerify(exactly = 1) { engine.refreshAllBalances() }
        }
    }

    @Test
    fun interruptedRefreshPreservesTheAcceptedSubmission() = runBlocking {
        with(ApprovedPayment()) {
            coEvery { engine.refreshAllBalances() } throws kotlinx.coroutines.CancellationException()
            val result = dataSource.submitApprovedTransaction(payment, PaymentSubmissionAdmission({}, {}))
            val success = assertIs<SubmitResult.Success>(result)
            assertEquals(listOf(TransactionSubmitResult.Success(id).txIdString()), success.txIds)
            coVerify(exactly = 1) { broadcaster.submit(transaction, target) }
        }
    }

    @Test
    fun interruptedCreationWithAnActiveCallerIsUncertainAndNeverBroadcasts() = runBlocking {
        with(ApprovedPayment()) {
            coEvery { broadcaster.createProposedTransactions(proposal, any(), any()) } throws
                kotlinx.coroutines.CancellationException()
            val result = dataSource.submitApprovedTransaction(payment, PaymentSubmissionAdmission({}, {}))
            assertEquals(
                SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN,
                assertIs<SubmitResult.GrpcFailure>(result).reason
            )
            coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
        }
    }

    @Test
    fun cancellingTheCallerDuringCreationStillStopsTheOperation() = runBlocking {
        with(ApprovedPayment()) {
            val entered = CompletableDeferred<Unit>()
            coEvery { broadcaster.createProposedTransactions(proposal, any(), any()) } coAnswers {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            val pending = async { dataSource.submitApprovedTransaction(payment, PaymentSubmissionAdmission({}, {})) }
            kotlinx.coroutines.withTimeout(5_000) { entered.await() }
            pending.cancel()
            assertFailsWith<kotlinx.coroutines.CancellationException> { pending.await() }
            coVerify(exactly = 0) { broadcaster.submit(any(), any()) }
            coVerify(exactly = 0) { engine.refreshTransactions() }
        }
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

    @Test
    fun transparentOnlyUnifiedAddressCannotCarryAMemo() = runBlocking {
        val sdk = mockk<Synchronizer>()
        val source = dataSource(sdk)
        coEvery { sdk.canReceiveMemo(RECIPIENT) } returns false
        val proposal = poolProposal(ValuePool.Orchard, ValuePool.Transparent, ValuePool.Orchard)
        coEvery { sdk.proposeTransfer(any(), any(), any(), any()) } returns proposal
        assertFailsWith<TransactionProposalNotCreatedException> {
            source.createProposal(account, send().copy(memo = Memo("private")))
        }
        assertTrue(source.createProposal(account, send()).destination is WalletAddress.Unified)
        coVerify(exactly = 1) { sdk.proposeTransfer(any(), any(), any(), any()) }
    }

    @Test
    fun pqOnlyPaymentsUseCheckedDestinationAndRejectUnsupportedInputs() = runBlocking {
        val sdk = mockk<Synchronizer>()
        val source = dataSource(sdk)
        coEvery { sdk.isTPQAddress(RECIPIENT) } returns true
        val proposal = poolProposal(ValuePool.Orchard, ValuePool.Transparent, ValuePool.Orchard)
        coEvery { sdk.proposeTransfer(any(), any(), any(), any()) } returns proposal
        val minimum = send().copy(amount = Zatoshi(57L))
        assertTrue(source.createProposal(account, minimum).destination is WalletAddress.TPQ)
        assertFailsWith<TransactionProposalNotCreatedException> {
            source.createProposal(account, minimum.copy(amount = Zatoshi(56L)))
        }
        assertFailsWith<TransactionProposalNotCreatedException> {
            source.createProposal(account, minimum.copy(memo = Memo("private")))
        }
        val ledger = mockk<co.electriccoin.zcash.ui.common.model.LedgerAccount> {
            every { isSpendable } returns true
        }
        assertFailsWith<TransactionProposalNotCreatedException> { source.createProposal(ledger, minimum) }
        coVerify(exactly = 1) { sdk.proposeTransfer(any(), any(), any(), any()) }
    }

    @Test
    fun uriReceiverUsesTheSamePqRulesBeforeProposal() = runBlocking {
        val sdk = mockk<Synchronizer>()
        val source = dataSource(sdk)
        coEvery { sdk.validateAddress(ZIP321_RECIPIENT) } returns AddressType.Unified
        coEvery { sdk.isTPQAddress(ZIP321_RECIPIENT) } returns true
        val uri = "zcash:$ZIP321_RECIPIENT?amount=0.00000057"
        val proposal = poolProposal(ValuePool.Orchard, ValuePool.Transparent, ValuePool.Orchard)
        coEvery { sdk.proposeTransfer(any(), any(), any(), any()) } returns proposal
        val result = source.createZip321Proposal(account, uri)
        assertTrue(result.destination is WalletAddress.TPQ)
        assertEquals(ZIP321_RECIPIENT, result.destination.address)
        assertEquals(Zatoshi(57L), result.amount)
        coVerify(exactly = 1) { sdk.proposeTransfer(any(), any(), any(), any()) }
        val labeled = "$uri&label=Invoice"
        coEvery { sdk.proposeFulfillingPaymentUri(any(), labeled) } returns proposal
        source.createZip321Proposal(account, labeled)
        assertFailsWith<TransactionProposalNotCreatedException> {
            source.createZip321Proposal(account, uri.dropLast(1) + "6")
        }
        coVerify(exactly = 1) { sdk.proposeFulfillingPaymentUri(any(), any()) }
    }

    private fun dataSource(synchronizer: Synchronizer): ProposalDataSource {
        coEvery { synchronizer.validateAddress(RECIPIENT) } returns AddressType.Unified
        coEvery { synchronizer.isTPQAddress(RECIPIENT) } returns false
        coEvery { synchronizer.canReceiveMemo(RECIPIENT) } returns true
        return ProposalDataSourceImpl(
            synchronizerProvider = mockk { coEvery { getSynchronizer() } returns synchronizer },
            lightWalletEndpointProvider = mockk(),
            isServerSelectionAutomaticProvider = mockk(),
            persistableWalletProvider = mockk()
        )
    }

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
