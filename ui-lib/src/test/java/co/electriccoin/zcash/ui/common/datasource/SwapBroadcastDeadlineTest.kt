package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.CreatedTransaction
import cash.z.ecc.android.sdk.model.FirstClassByteArray
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Pczt
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.TransactionSubmitResult
import cash.z.ecc.android.sdk.model.UnifiedSpendingKey
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.ui.common.provider.WalletServerSelection
import co.electriccoin.zcash.ui.common.model.FakeSwapQuote
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuote
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepositoryImpl
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SwapQuoteData
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ProcessSwapTransactionUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Real repositories and shared submission pipeline; only SDK, storage and endpoint I/O are mocked. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SwapBroadcastDeadlineTest {
    @Test
    fun expiryWhileWaitingForSynchronizerPreventsSoftwareAndPcztCreation() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware, pauseBeforeCreation = true)
            fixture.prepare()
            assertIs<IllegalStateException>(fixture.whileSuspended { fixture.expire() }.exceptionOrNull())
            fixture.verifyNoCreation()
            fixture.verifyNoAppBroadcast()
        }
    }

    @Test
    fun expiryDuringCreationLeavesSoftwareAndPcztFundingUncertain() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware)
            fixture.prepare()
            val result = fixture.whileSuspended { fixture.expire() }
            fixture.verifyUncertain(result)
            fixture.verifyNoAppBroadcast()
            fixture.notifyProvider(result.getOrThrow())
            coVerify(exactly = 0) { fixture.swaps.submitDepositTransaction(any(), any()) }
            // The durable reference remains reserved, so repeating approval cannot create a second funding.
            assertTrue(runCatching { fixture.submit() }.isFailure)
            fixture.verifyNoAppBroadcast()
        }
    }

    @Test
    fun expiryWhileReadingEndpointsPreventsSoftwareAndPcztCreation() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware, pauseEndpoints = true)
            fixture.prepare()
            assertIs<IllegalStateException>(fixture.whileSuspended { fixture.expire() }.exceptionOrNull())
            fixture.verifyNoCreation()
            fixture.verifyNoAppBroadcast()
        }
    }

    @Test
    fun anExpiredExactOutputPaymentCannotCreateOrSubmitAfterEndpointWait() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware, pauseEndpoints = true)
            fixture.prepare(SwapMode.EXACT_OUTPUT)
            assertIs<IllegalStateException>(fixture.whileSuspended { fixture.expire() }.exceptionOrNull())
            fixture.verifyNoCreation()
            fixture.verifyNoAppBroadcast()
        }
    }

    @Test
    fun anOrdinarySendCanSubmitAfterTheSameElapsedWaitWithoutAQuote() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware, pauseEndpoints = true)
            fixture.prepare(mode = null)
            assertIs<SubmitResult.Success>(fixture.whileSuspended { fixture.expire() }.getOrThrow())
            coVerify(exactly = 1) { fixture.broadcaster.submit(fixture.transactions.single(), any()) }
        }
    }

    @Test
    fun replacementDuringCreationKeepsUncertainTrackingAndPreventsAppBroadcast() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware)
            fixture.prepare()
            fixture.verifyUncertain(fixture.whileSuspended { fixture.clear() })
            fixture.verifyNoAppBroadcast()
        }
    }

    @Test
    fun liveReviewedSoftwareAndPcztTransactionsStillBroadcast() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware)
            fixture.prepare()
            ShadowLog.clear()
            val result = assertIs<SubmitResult.Success>(fixture.whileSuspended {}.getOrThrow())
            coVerify(exactly = 1) { fixture.broadcaster.submit(fixture.transactions[0], any()) }
            val transactionId = result.txIds.single()
            assertTrue(transactionId.isNotBlank())
            fixture.notifyProvider(result)
            coVerify(exactly = 1) { fixture.swaps.submitDepositTransaction(transactionId, any()) }
            val messages = ShadowLog.getLogs().map { it.msg }
            assertTrue(messages.any { "submitting to 1 endpoint(s)" in it })
            assertFalse(messages.any { transactionId in it })
        }
    }

    @Test
    fun expiryAfterAnUncertainFirstLegPreservesEveryCreatedLegAndTracking() = runBlocking {
        for (hardware in listOf(false, true)) {
            val fixture = Fixture(hardware, legs = 2)
            fixture.prepare()
            val endpointDetail = "synthetic uncertain response"
            coEvery { fixture.broadcaster.submit(fixture.transactions[0], any()) } answers {
                fixture.expire()
                TransactionSubmitResult.Failure(fixture.transactions[0].txId, true, -1, endpointDetail)
            }
            ShadowLog.clear()
            assertIs<SubmitResult.GrpcFailure>(fixture.whileSuspended {}.getOrThrow())
            assertFalse(ShadowLog.getLogs().any { endpointDetail in it.msg })
            for (transaction in fixture.transactions) {
                coVerify(exactly = 1) { fixture.broadcaster.submit(transaction, any()) }
            }
            coVerify(exactly = 1) {
                fixture.metadata.markTxAsSwap(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(),
                    account = any(), walletWriteToken = 0L, reservationCreatedAt = ofType<java.time.Instant>(),
                )
            }
        }
    }

    private class Fixture(
        private val hardware: Boolean,
        private val pauseEndpoints: Boolean = false,
        legs: Int = 1,
        private val pauseBeforeCreation: Boolean = false,
    ) {
        val synchronizer = mockk<Synchronizer>()
        val broadcaster = synchronizer.apply { every { broadcaster } returns mockk() }.broadcaster
        val metadata = mockk<MetadataRepository>(relaxed = true)
        val transactions = (1..legs).map {
            CreatedTransaction(
                FirstClassByteArray(ByteArray(32) { _ -> it.toByte() }), FirstClassByteArray(byteArrayOf(1, 2)), null
            )
        }
        private val endpoint = LightWalletEndpoint("synthetic.invalid", 443, true)
        private val entered = CompletableDeferred<Unit>()
        private val released = CompletableDeferred<Unit>()
        private var wall = Instant.parse("2099-12-31T23:59:59Z")
        private val clock = object : kotlin.time.Clock { override fun now() = wall }
        private var elapsed = 0L
        private var publication: SwapQuoteData.Success? = null
        private val key = mockk<UnifiedSpendingKey>()
        private val accounts = mockk<AccountDataSource>()
        private val signer = mockk<co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider>()
        private var prepared = false
        private val dataSource = ProposalDataSourceImpl(
            mockk {
                coEvery { getSynchronizer() } coAnswers {
                    if (pauseBeforeCreation && prepared) pause()
                    this@Fixture.synchronizer
                }
            },
            mockk { every { getEndpoints() } returns listOf(endpoint) },
            mockk {
                coEvery { getServerSelection() } coAnswers {
                    if (pauseEndpoints) pause()
                    WalletServerSelection(this@Fixture.endpoint, isAutomatic = true)
                }
            }
        )
        val swaps = mockk<SwapRepository>(relaxed = true)
        private val tracking = ProcessSwapTransactionUseCase(metadata, swaps)

        suspend fun notifyProvider(result: SubmitResult) = tracking(reviewed as SwapTransactionProposal, result)
        private val software = ZashiProposalRepositoryImpl(
            accounts, dataSource, mockk { coEvery { getZashiSpendingKey() } returns key }, tracking
        )
        private val keystone = KeystoneProposalRepositoryImpl(accounts, dataSource, signer, tracking)
        private lateinit var reviewed: TransactionProposal

        init {
            coEvery { metadata.getSwapMetadata(any(), any(), walletWriteToken = any()) } returns null
            coEvery {
                metadata.markTxAsSwap(
                    any(), any(), any(), any(), any(), any(), any(), any(), any(),
                    account = any(), walletWriteToken = 0L, reservationCreatedAt = ofType<java.time.Instant>(),
                )
            } returns true
            coEvery { broadcaster.createProposedTransactions(any(), any()) } coAnswers {
                if (!pauseEndpoints) pause()
                transactions
            }
            coEvery { broadcaster.createTransactionFromPczt(any(), any()) } coAnswers {
                if (!pauseEndpoints) pause()
                transactions
            }
            coEvery { broadcaster.submit(any(), any()) } answers {
                TransactionSubmitResult.Success(firstArg<CreatedTransaction>().txId)
            }
        }

        suspend fun prepare(mode: SwapMode? = SwapMode.EXACT_INPUT) {
            val destination = WalletAddress.Unified.new("synthetic-deposit")
            val amount = Zatoshi(100000000)
            val memo = Memo("")
            val proposal = mockk<Proposal> { every { totalFeeRequired() } returns Zatoshi(1000) }
            val quote = mode?.let(::makeQuote)
            publication = quote?.let {
                SwapQuoteData.Success(it, fundingClock = clock, elapsedRealtime = { elapsed }).also { entry ->
                    assertTrue(entry.canFund())
                }
            }
            reviewed = when {
                quote == null -> RegularTransactionProposal(destination, amount, memo, proposal)
                mode == SwapMode.EXACT_OUTPUT ->
                    ExactOutputSwapTransactionProposal(destination, amount, memo, proposal, quote, mockk())
                else -> ExactInputSwapTransactionProposal(destination, amount, memo, proposal, quote, mockk())
            }
            if (hardware) {
                keystone.transactionProposal.value = reviewed
                coEvery { accounts.getSelectedAccount() } returns mockk<ZodlAccount> {
                    every { sdkAccount } returns mockk(relaxed = true)
                    every { isSpendable } returns true
                }
                coEvery { synchronizer.createPcztFromProposal(any(), any()) } returns Pczt(byteArrayOf(1))
                coEvery { synchronizer.addProofsToPczt(any()) } returns Pczt(byteArrayOf(2))
                coEvery { signer.parsePczt(any()) } returns
                    ("keystone:fw_version".toByteArray() + byteArrayOf(3, 13, 0, 1))
                keystone.createPCZTFromProposal()
                keystone.approveForSigning(reviewed, publication)
                keystone.parsePCZT(mockk(), checkNotNull(keystone.signingPreparationId()))
            } else {
                software.transactionProposal.value = reviewed
            }
            prepared = true
        }

        private fun makeQuote(mode: SwapMode): SwapQuote {
            val quote = FakeSwapQuote(
                originAsset = SwapAssetTestFixture.zecAsset(), destinationAsset = SwapAssetTestFixture.asset(),
                mode = mode, amountIn = BigDecimal("100000000"),
                amountInFormatted = BigDecimal.ONE, amountOutFormatted = BigDecimal.ONE,
                depositAddress = "synthetic-deposit", destinationAddress = "synthetic-recipient",
                refundAddress = "synthetic-refund",
            )
            return object : SwapQuote by quote {
                override val deadline = Instant.parse("2100-01-01T00:00:00Z")
            }
        }

        suspend fun submit(): SubmitResult =
            if (hardware) keystone.submit(reviewed) else software.submit(reviewed, publication)

        suspend fun whileSuspended(change: () -> Unit): Result<SubmitResult> = coroutineScope {
            withTimeout(5.seconds) {
                val result = async { runCatching { submit() } }
                select<Unit> {
                    entered.onAwait { }
                    result.onAwait {
                        throw AssertionError("Submission ended before the fixture pause", it.exceptionOrNull())
                    }
                }
                assertFalse(result.isCompleted)
                try {
                    change()
                } finally {
                    released.complete(Unit)
                }
                result.await()
            }
        }

        fun expire() {
            wall -= 2.seconds
            elapsed = 1_000L
        }
        fun clear() { if (hardware) keystone.clear() else software.clear() }
        fun verifyNoCreation() {
            coVerify(exactly = 0) { broadcaster.createProposedTransactions(any(), any()) }
            coVerify(exactly = 0) { broadcaster.createTransactionFromPczt(any(), any()) }
        }
        fun verifyUncertain(result: Result<SubmitResult>) {
            val pending = assertIs<SubmitResult.GrpcFailure>(result.getOrThrow())
            assertEquals(SubmitResult.GrpcFailure.Reason.SDK_STATE_UNCERTAIN, pending.reason)
            assertEquals(transactions.map { TransactionSubmitResult.Success(it.txId).txIdString() }, pending.txIds)
            coVerify(exactly = 0) { metadata.markSwapFundingNotSubmitted(any(), any(), any(), any(), any()) }
        }
        fun verifyNoAppBroadcast() { coVerify(exactly = 0) { broadcaster.submit(any(), any()) } }
        private suspend fun pause() {
            entered.complete(Unit)
            released.await()
        }
    }
}
