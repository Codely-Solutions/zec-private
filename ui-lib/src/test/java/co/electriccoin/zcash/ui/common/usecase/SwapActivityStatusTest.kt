package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOutput
import cash.z.ecc.android.sdk.model.TransactionPool
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.mapper.ActivityMapper
import co.electriccoin.zcash.ui.common.mapper.activityTitle
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.model.UnconfirmedPayout
import co.electriccoin.zcash.ui.common.model.metadata.MetadataSimpleSwapAssetV3
import co.electriccoin.zcash.ui.common.model.metadata.SwapMetadataV3
import co.electriccoin.zcash.ui.common.provider.SimpleSwapAssetProvider
import co.electriccoin.zcash.ui.common.repository.AddressBookRepository
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.repository.toBusinessObject
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StringResourceColor
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.test.runTest

class SwapActivityStatusTest {
    private val id = TransactionId.new(ByteArray(32))
    private val deposit = "fixture-deposit"
    private val overview = mockk<TransactionOverview> {
        every { minedHeight } returns null
        every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED
    }
    private val failed = SendTransaction.Failed(
        id, Zatoshi(100_000), null, 0, Zatoshi(10_000), emptyList(), overview, deposit
    )
    private val confirmed = SendTransaction.Success(
        id, failed.amount, Instant.EPOCH, 0, failed.fee, emptyList(), overview, deposit
    )

    @Test
    fun memoFailureKeepsTheReceiptAndRetriesOnlyTheFailedRead() = runTest {
        val book = MutableStateFlow<List<EnhancedABContact>?>(null)
        val transactions = mockk<TransactionRepository> {
            every { observeTransaction(id.txIdString()) } returns flowOf(confirmed)
            coEvery { getMemos(confirmed) } throws java.io.IOException() andThen listOf("synthetic")
            coEvery { resolveWalletAddress(deposit) } returns null
        }
        val metadata = mockk<MetadataRepository> {
            every { observeTransactionMetadata(confirmed) } returns flowOf(TransactionMetadata(false, true, null, null))
        }
        val contacts = mockk<AddressBookRepository> { every { this@mockk.contacts } returns book }
        val details = GetTransactionDetailByIdUseCase(transactions, contacts, metadata, mockk())
            .observe(id.txIdString()).filterNotNull().filter { it.memoRetry != null || it.memos != null }
            .produceIn(backgroundScope)
        val unavailable = details.receive()
        assertEquals(confirmed, unavailable.transaction)
        assertEquals(null, unavailable.memos)
        val retry = requireNotNull(unavailable.memoRetry)
        repeat(2) { retry.requestReload() }
        val loaded = details.receive()
        assertEquals(listOf("synthetic"), loaded.memos)
        assertEquals(null, loaded.memoRetry)
        coVerify(exactly = 2) { transactions.getMemos(confirmed) }
        coVerify(exactly = 1) { transactions.resolveWalletAddress(deposit) }
    }

    @Test
    fun receiptIsAvailableWhileContactsLoadAndFollowsLateChanges() = runTest {
        val book = MutableStateFlow<List<EnhancedABContact>?>(null)
        val transactions = mockk<TransactionRepository> {
            every { observeTransaction(id.txIdString()) } returns flowOf(confirmed)
            coEvery { getMemos(confirmed) } returns emptyList()
            coEvery { resolveWalletAddress(deposit) } returns null
        }
        val metadata = mockk<MetadataRepository> {
            every { observeTransactionMetadata(confirmed) } returns flowOf(TransactionMetadata(false, true, null, null))
        }
        val contacts = mockk<AddressBookRepository> { every { this@mockk.contacts } returns book }
        val details = GetTransactionDetailByIdUseCase(transactions, contacts, metadata, mockk())
            .observe(id.txIdString()).filterNotNull().distinctUntilChangedBy { it.contactLoaded to it.contact }
            .produceIn(backgroundScope)
        val receipt = details.receive()
        assertEquals(confirmed, receipt.transaction)
        assertEquals(false, receipt.contactLoaded)
        val match = mockk<EnhancedABContact> {
            every { address } returns deposit
            every { contact.chain } returns null
        }
        book.value = listOf(match)
        assertEquals(match, details.receive().contact)
        book.value = emptyList()
        val updated = details.receive()
        assertEquals(true, updated.contactLoaded)
        assertEquals(null, updated.contact)
    }

    @Test
    fun accountSwitchClearsOldDetailsBeforeNewMetadataArrives() = runTest {
        val first = confirmed.copy(accountUuid = AccountUuid.new(ByteArray(16) { 1 }))
        val other = confirmed.copy(accountUuid = AccountUuid.new(ByteArray(16) { 2 }))
        val source = MutableStateFlow(first)
        val transactions = mockk<TransactionRepository> {
            every { observeTransaction(id.txIdString()) } returns source
            coEvery { getMemos(any()) } returns emptyList()
            coEvery { resolveWalletAddress(deposit) } returns null
        }
        val metadata = mockk<MetadataRepository> {
            every { observeTransactionMetadata(first) } returns flowOf(TransactionMetadata(false, true, null, null))
            every { observeTransactionMetadata(other) } returns emptyFlow()
        }
        val contacts = mockk<AddressBookRepository> {
            every { this@mockk.contacts } returns flowOf(emptyList())
        }
        val details = GetTransactionDetailByIdUseCase(transactions, contacts, metadata, mockk())
            .observe(id.txIdString()).distinctUntilChangedBy { it?.transaction }.produceIn(backgroundScope)
        assertEquals(first, details.receive()?.transaction)
        source.value = other
        assertEquals(null, details.receive())
    }

    @Test
    fun aRejectedFundingLegDoesNotOverrideTheProviderOutcome() {
        val rejected = failed.copy(rejection = cash.z.ecc.android.sdk.model.SubmitRejection.INVALID)
        assertEquals(stringRes(R.string.rejected_invalid), activity(rejected, null).title)
        listOf(SwapStatus.SUCCESS, SwapStatus.REFUNDED, SwapStatus.PROCESSING, SwapStatus.INCOMPLETE_DEPOSIT).forEach {
            val saved = swap(it)
            assertEquals(activity(confirmed, saved).title, activity(rejected, saved).title)
        }
    }

    @Test
    fun activityShowsSwappedWhenDetailsConfirmSuccessBeforeWalletSyncCatchesUp() = runTest {
        val storedSwap = swap(SwapStatus.PENDING)
        val metadata = MutableStateFlow(TransactionMetadata(false, true, null, storedSwap))
        val origin = SwapAssetTestFixture.zecAsset()
        val destination = SwapAssetTestFixture.asset(tokenTicker = "btc", chainTicker = "btc")
        val remote = mockk<SwapQuoteStatus> {
            every { refundedFormatted } returns null
            every { status } returns SwapStatus.SUCCESS
            every { mode } returns SwapMode.EXACT_INPUT
            every { amountOutFormatted } returns BigDecimal("0.0001")
            every { originAsset } returns origin
            every { destinationAsset } returns destination
        }
        val metadataRepository = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap(deposit) } returns TrackedSwap(storedSwap, mockk(), 0L) { true }
            every { observeTransactionMetadata(failed) } returns metadata
            coEvery { updateSwap(any(), remote) } coAnswers {
                metadata.value = metadata.value.copy(swapMetadata = storedSwap.copy(recordedStatus = remote.status))
            }
        }
        val transactions = mockk<TransactionRepository> {
            every { observeTransaction(id.txIdString()) } returns flowOf(failed)
            coEvery { getMemos(failed) } returns emptyList()
            coEvery { resolveWalletAddress(deposit) } returns null
        }
        val contacts = mockk<AddressBookRepository> {
            every { this@mockk.contacts } returns flowOf(emptyList())
        }
        val swaps = mockk<SwapRepository> {
            coEvery { checkSwapStatus(storedSwap) } returns remote
        }
        assertFailed(activity(failed, metadata.value.swapMetadata), stringRes(R.string.swapStatus_swapFailed))
        val details = GetTransactionDetailByIdUseCase(
            transactions, contacts, metadataRepository, GetSwapStatusUseCase(metadataRepository, swaps)
        ).observe(id.txIdString()).filterNotNull().first { it.swap?.status != null }

        assertEquals(SwapStatus.SUCCESS, details.swap?.status?.status)
        assertEquals(SwapStatus.SUCCESS, storedSwap.outgoingStatus(failed, details.swap?.status?.status))
        coVerify(exactly = 1) { metadataRepository.updateSwap(any(), remote) }
        val settled = activity(details.transaction, metadata.value.swapMetadata)
        assertEquals(stringRes(R.string.swapStatus_swapped), settled.title)
        assertEquals(R.drawable.ic_transaction_sent, settled.bigIcon)
        assertEquals(StringResourceColor.PRIMARY, settled.amountColor())
        assertEquals(settled.title, activity(confirmed, metadata.value.swapMetadata).title)
    }

    @Test
    fun providerFailureRemainsVisibleAfterTheFundingTransactionConfirms() {
        val metadata = swap(SwapStatus.FAILED)
        assertFailed(activity(confirmed, metadata), stringRes(R.string.swapStatus_swapFailed))
        assertEquals(SwapStatus.FAILED, metadata.outgoingStatus(confirmed, SwapStatus.FAILED))
    }

    @Test
    fun legacyMetadataWithoutARecordedStatusCannotOverrideALocalFailure() {
        assertFailed(activity(failed, swap(null)), stringRes(R.string.swapStatus_swapFailed))
        assertFailed(activity(failed, null), stringRes(R.string.transaction_history_sending_failed))
    }

    @Test
    fun offlineDetailsPreferTheSettlementSavedByAnotherPoll() {
        val stale = mockk<SwapQuoteStatus>(relaxed = true) {
            every { status } returns SwapStatus.PROCESSING
        }
        val details = SwapQuoteStatusData(status = stale, isLoading = false, error = IllegalStateException())
        val saved = swap(SwapStatus.REFUNDED).copy(refund = BigDecimal.TEN)
        val updated = details.withCurrentSettlement(saved)
        assertEquals(null, updated.status)
        assertEquals(BigDecimal.TEN, updated.refund)
        assertEquals(SwapStatus.REFUNDED, saved.outgoingStatus(confirmed, updated.status?.status))
        assertEquals(stale, details.withCurrentSettlement(swap(SwapStatus.PENDING)).status)
        val warning = swap(SwapStatus.PROCESSING).copy(payoutUnconfirmed = true)
        assertEquals(null, details.withCurrentSettlement(warning).status)
        assertEquals(warning, details.withCurrentSettlement(warning).savedMetadata)
        for (late in listOf(SwapStatus.FAILED, SwapStatus.EXPIRED)) {
            every { stale.status } returns late
            assertEquals(null, details.withCurrentSettlement(saved).status)
            assertEquals(null, details.withCurrentSettlement(swap(SwapStatus.SUCCESS)).status)
            assertEquals(stale, details.withCurrentSettlement(swap(null)).status)
        }
    }

    @Test
    fun legacyFundingWithoutAcceptedSettlementRemainsTrackable() {
        val legacy = swap(null)
        assertEquals(SwapStatus.PENDING, legacy.status)
        assertEquals(SwapStatus.PENDING, legacy.outgoingStatus(confirmed))
        assertEquals(SwapStatus.FAILED, legacy.outgoingStatus(failed))
        assertEquals(SwapStatus.SUCCESS, legacy.copy(mode = SwapMode.FLEX_INPUT).status)
        assertEquals(SwapStatus.SUCCESS, legacy.outgoingStatus(confirmed, SwapStatus.SUCCESS))
    }

    @Test
    fun actionNeededStaysVisibleBeforeAndAfterFundingLinks() {
        for (mode in SwapMode.entries) {
            val incomplete = swap(SwapStatus.INCOMPLETE_DEPOSIT).copy(mode = mode)
            val uncertain = incomplete.copy(recordedStatus = SwapStatus.PROCESSING, payoutUnconfirmed = true)
            for ((saved, label) in listOf(
                incomplete to R.string.swapAndPay_status_incompleteDeposit,
                uncertain to R.string.private_payout_unconfirmed,
            )) {
                assertEquals(stringRes(label), saved.activityTitle(saved.status))
                assertEquals(stringRes(label), activity(confirmed, saved).title)
            }
        }
    }

    @Test
    fun unconfirmedPaymentIsNotPaidWhenFundingConfirms() {
        val payment = swap(null).copy(mode = SwapMode.EXACT_OUTPUT)
        assertEquals(SwapStatus.PENDING, payment.outgoingStatus(confirmed))
        assertEquals(SwapStatus.FAILED, payment.outgoingStatus(failed))
        assertEquals(SwapStatus.REFUNDED, payment.outgoingStatus(confirmed, SwapStatus.REFUNDED))
    }

    @Test
    fun oldCrossPaySuccessNeedsVerificationWithoutBackgroundDisclosure() {
        val assets = mockk<SimpleSwapAssetProvider> {
            every { get("zec", "zec") } returns SwapAssetTestFixture.zecSimpleAsset()
            every { get("btc", "btc") } returns SwapAssetTestFixture.simpleAsset()
        }
        val stored = SwapMetadataV3(
            depositAddress = deposit, provider = "near", totalFees = Zatoshi(0),
            totalUSDFeesInternal = BigDecimal.ZERO, lastUpdated = Instant.EPOCH,
            fromAsset = MetadataSimpleSwapAssetV3("zec", "zec"),
            toAsset = MetadataSimpleSwapAssetV3("btc", "btc"),
            exactInput = false, status = SwapStatus.SUCCESS, amountOutFormatted = BigDecimal.ONE
        )
        val old = stored.toBusinessObject(assets)
        assertEquals(false, old.needsBackgroundRefresh)
        assertEquals(null, old.recordedStatus)
        assertEquals(stringRes(R.string.private_payment_unverified), activity(confirmed, old).title)
        assertEquals(R.drawable.ic_transaction_paying, activity(confirmed, old).bigIcon)
        val checked = stored.copy(outputVerified = true).toBusinessObject(assets)
        assertEquals(stringRes(R.string.swapStatus_paid), activity(confirmed, checked).title)
        val ordinary = stored.copy(exactInput = true).toBusinessObject(assets)
        assertEquals(stringRes(R.string.swapStatus_swapped), activity(confirmed, ordinary).title)
        assertEquals(true, stored.copy(status = SwapStatus.PROCESSING).toBusinessObject(assets).needsBackgroundRefresh)
    }

    @Test
    fun crossPayUsesTheSameSettlementRule() {
        val metadata = swap(SwapStatus.SUCCESS).copy(mode = SwapMode.EXACT_OUTPUT)
        val paid = activity(failed, metadata)
        assertEquals(stringRes(R.string.swapStatus_paid), paid.title)
        assertEquals(R.drawable.ic_transaction_paid, paid.bigIcon)
        assertEquals(StringResourceColor.PRIMARY, paid.amountColor())
        val paymentFailed = activity(confirmed, metadata.copy(recordedStatus = SwapStatus.FAILED))
        assertEquals(stringRes(R.string.swapStatus_paymentFailed), paymentFailed.title)
        assertEquals(R.drawable.ic_transaction_pay_failed, paymentFailed.bigIcon)
        assertEquals(StringResourceColor.NEGATIVE, paymentFailed.amountColor())
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    @Test
    fun bothReceiptsKeepThePayoutWarningAcrossFailedManualRefreshUntilCorrected() = runTest {
        val stored = swap(SwapStatus.PENDING)
        val payment = TransactionMetadata(false, true, null, stored)
        val metadata = mockk<MetadataRepository>(relaxed = true) {
            coEvery { trackedSwap(deposit) } returns TrackedSwap(stored, mockk(), 0L) { true }
            every { observeTransactionMetadata(confirmed) } returns flowOf(payment)
        }
        val transactions = mockk<TransactionRepository> {
            every { observeTransaction(id.txIdString()) } returns flowOf(confirmed)
            coEvery { getMemos(confirmed) } returns emptyList()
            coEvery { resolveWalletAddress(deposit) } returns null
        }
        val contacts = mockk<AddressBookRepository> { every { this@mockk.contacts } returns flowOf(emptyList()) }
        val corrected = mockk<SwapQuoteStatus>(relaxed = true) {
            every { status } returns SwapStatus.SUCCESS
            every { statusUpdatedAt } returns Instant.EPOCH
            every { refundedFormatted } returns null
        }
        val short = UnconfirmedPayout(corrected, BigDecimal.TEN)
        for (linked in listOf(true, false)) {
            val swaps = mockk<SwapRepository> {
                coEvery { checkSwapStatus(stored) } returns short andThenThrows
                    IllegalStateException("offline") andThen corrected
            }
            val lookup = GetSwapStatusUseCase(metadata, swaps)
            val receipts = if (linked) {
                GetTransactionDetailByIdUseCase(transactions, contacts, metadata, lookup)
                    .observe(id.txIdString()).filterNotNull().map { it.swap to it.reloadHandle }
            } else {
                GetReloadableSwapQuoteUseCase(lookup).observe(deposit).map { it.data to it.handle }
            }
            val updates = receipts.filter { it.first?.isLoading == false }.produceIn(backgroundScope)
            val initial = updates.receive()
            val started = kotlin.time.TimeSource.Monotonic.markNow()
            val virtualStart = testScheduler.currentTime
            assertEquals(short, initial.first?.status)
            initial.second.requestReload()
            suspend fun nextResult() = updates.receive().let { update ->
                if (update.first?.checkingPayout == true) {
                    assertEquals(short, update.first?.status)
                    updates.receive()
                } else {
                    update
                }
            }
            val offline = nextResult()
            assertEquals("offline", offline.first?.error?.message)
            assertEquals(short, offline.first?.status)
            offline.second.requestReload()
            val paid = nextResult()
            kotlin.test.assertTrue(started.elapsedNow().inWholeSeconds < 30)
            assertEquals(virtualStart, testScheduler.currentTime)
            assertEquals(corrected, paid.first?.status)
            assertEquals(null, paid.first?.error)
            updates.cancel()
        }
        coVerify(exactly = 2) { metadata.trackedSwap(deposit) }
    }

    private fun swap(status: SwapStatus?) =
        TransactionSwapMetadata(
            depositAddress = deposit,
            provider = "near",
            totalFees = Zatoshi(0),
            totalFeesUsd = BigDecimal.ZERO,
            lastUpdated = Instant.EPOCH,
            origin = SwapAssetTestFixture.zecSimpleAsset(),
            destination = SwapAssetTestFixture.simpleAsset(),
            mode = SwapMode.EXACT_INPUT,
            recordedStatus = status,
            amountOutFormatted = BigDecimal.ZERO
        )

    @Test
    fun shieldedBadgeWaitsForOutgoingDetails() {
        every { overview.minedHeight } returns cash.z.ecc.android.sdk.model.BlockHeight.new(100L)
        val privateOutput = mockk<TransactionOutput> { every { pool } returns TransactionPool.ORCHARD }
        val publicOutput = mockk<TransactionOutput> { every { pool } returns TransactionPool.TRANSPARENT }
        val received = ReceiveTransaction.Success(id, confirmed.amount, Instant.EPOCH, 0, emptyList(), overview, null)
        val shielded = confirmed.copy(transactionOutputs = listOf(privateOutput))
        every { overview.raw } returns null
        assertEquals(false, activity(shielded, null).isShielded)
        every { overview.raw } returns cash.z.ecc.android.sdk.model.FirstClassByteArray(byteArrayOf(1))
        assertEquals(false, activity(confirmed, null).isShielded)
        assertEquals(false, activity(received, null).isShielded)
        assertEquals(true, activity(shielded, null).isShielded)
        val ironwood = TransactionOutput(TransactionPool.IRONWOOD)
        val outputs = listOf(privateOutput, ironwood, TransactionOutput(TransactionPool.SAPLING))
        assertEquals(true, activity(confirmed.copy(transactionOutputs = outputs), null).isShielded)
        assertEquals(true, activity(received.copy(transactionOutputs = listOf(ironwood)), null).isShielded)
        for (mixed in listOf(listOf(publicOutput), listOf(publicOutput, privateOutput), outputs + publicOutput)) {
            assertEquals(false, activity(confirmed.copy(transactionOutputs = mixed), null).isShielded)
        }
    }

    private fun activity(transaction: Transaction, swap: TransactionSwapMetadata?) =
        ActivityMapper().createTransactionState(
            ActivityData.ByTransaction(transaction, TransactionMetadata(false, true, null, swap)),
            Instant.EPOCH, {}, {}, {}
        )

    private fun assertFailed(activity: ActivityState, title: StringResource) {
        assertEquals(title, activity.title)
        assertEquals(R.drawable.ic_transaction_send_failed, activity.bigIcon)
        assertEquals(StringResourceColor.NEGATIVE, activity.amountColor())
    }

    private fun ActivityState.amountColor() = assertIs<StyledStringResource.ByStringResource>(value).style.color
}
