package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.TransactionId
import cash.z.ecc.android.sdk.model.TransactionOverview
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.Zip318Kind
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.mapper.SwapSupportMapper
import co.electriccoin.zcash.ui.common.model.DynamicSwapAddress
import co.electriccoin.zcash.ui.common.model.SimpleSwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.SwapAssetTestFixture
import co.electriccoin.zcash.ui.common.model.SwapCatalogTestFixture
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapQuoteStatus
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.common.repository.ReceiveTransaction
import co.electriccoin.zcash.ui.common.repository.RecipientKind
import co.electriccoin.zcash.ui.common.repository.SendTransaction
import co.electriccoin.zcash.ui.common.repository.Transaction
import co.electriccoin.zcash.ui.common.repository.TransactionMetadata
import co.electriccoin.zcash.ui.common.repository.TransactionNoteOwner
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.DetailedTransactionData
import co.electriccoin.zcash.ui.common.usecase.GetTransactionDetailByIdUseCase
import co.electriccoin.zcash.ui.common.usecase.MarkTxMemoAsReadUseCase
import co.electriccoin.zcash.ui.common.usecase.ReloadHandle
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.TickerLocation.HIDDEN
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.design.util.stringResByTransactionId
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveTransparentState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendShieldedState
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwapState
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import java.math.BigDecimal
import java.time.Instant
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

@OptIn(ExperimentalCoroutinesApi::class)
abstract class TransactionDetailFixture {
    protected val dispatcher = StandardTestDispatcher()
    protected val store = ViewModelStore()
    protected val router = mockk<NavigationRouter>(relaxed = true)
    protected val readMemo = mockk<MarkTxMemoAsReadUseCase>(relaxed = true)
    protected val clipboard = mockk<CopyToClipboardUseCase>(relaxed = true)
    protected val refresh = mockk<co.electriccoin.zcash.ui.common.usecase.FixEnhancementUseCase>(relaxUnitFun = true)
    protected val reload = mockk<ReloadHandle>(relaxed = true)
    protected val overview = mockk<TransactionOverview> {
        every { minedHeight } returns null
        every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED
    }
    protected val sent = SendTransaction.Success(
        TransactionId.new(ByteArray(32) { 1 }), Zatoshi(123_456_789), Instant.EPOCH,
        0, Zatoshi(10_000), emptyList(), overview, "fixture-deposit"
    )

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        mockkObject(FiatCurrency.USD)
        every { FiatCurrency.USD.symbol } returns "$"
    }

    @AfterTest
    fun tearDown() {
        store.clear()
        unmockkObject(FiatCurrency.USD)
        Dispatchers.resetMain()
    }

    protected fun assertLocalFunding(state: TransactionDetailState, assetId: String) {
        assertEquals(stringRes(sent.amount, HIDDEN), state.header.amount, assetId)
        val info = assertIs<SendSwapState>(state.info, assetId)
        assertEquals(stringRes(Zatoshi(10_000)), info.totalFees, assetId)
        assertEquals(stringResByTransactionId(sent.id.txIdString(), abbreviated = false), info.transactionId, assetId)
        assertEquals(listOf(sent.id.txIdString()), state.explorerLinks.map { it.transactionId }, assetId)
    }

    protected fun status(value: SwapStatus, origin: SwapAsset, destination: SwapAsset): SwapQuoteStatus =
        object : SwapQuoteStatus {
            override val originAsset = origin
            override val destinationAsset = destination
            override val depositAddress = DynamicSwapAddress("fixture-deposit")
            override val destinationAddress = DynamicSwapAddress("fixture-recipient")
            override val timestamp = Instant.EPOCH
            override val deadline = kotlin.time.Instant.fromEpochSeconds(0)
            override val status = value
            override val mode = SwapMode.EXACT_INPUT
            override val amountInFormatted = BigDecimal.ONE
            override val amountOutFormatted = BigDecimal("0.0001")
            override val executedAmountOut = amountOutFormatted.takeIf { value == SwapStatus.SUCCESS }
            override val amountInUsd = BigDecimal("30")
            override val amountOutUsd = BigDecimal("29")
            override val refundedFormatted: BigDecimal? = null
            override val depositedAmountFormatted = BigDecimal.ONE
            override val maxSlippage = BigDecimal.ONE
            override val isSlippageRealized = false
        }
    protected fun swapMetadata(
        status: SwapStatus,
        origin: SimpleSwapAsset = SwapAssetTestFixture.zecSimpleAsset(),
        destination: SimpleSwapAsset = SwapAssetTestFixture.simpleAsset(),
    ) = TransactionSwapMetadata(
        depositAddress = "fixture-deposit",
        provider = "near",
        totalFees = Zatoshi(10_000),
        totalFeesUsd = BigDecimal("0.01"),
        lastUpdated = Instant.EPOCH,
        origin = origin,
        destination = destination,
        mode = SwapMode.EXACT_INPUT,
        recordedStatus = status,
        amountOutFormatted = BigDecimal("0.0001")
    )

    protected fun data(
        transaction: Transaction,
        metadata: TransactionSwapMetadata? = null,
        swap: SwapQuoteStatusData? = null
    ) = DetailedTransactionData(
        transaction = transaction,
        memos = emptyList(),
        contact = null,
        metadata = TransactionMetadata(
            false, true, null, metadata,
            noteOwner = transaction.accountUuid?.let { TransactionNoteOwner(it, 0L) },
        ),
        swap = swap,
        reloadHandle = reload,
        recipient = null
    )

    protected suspend fun state(data: DetailedTransactionData): TransactionDetailState =
        withTimeout(10_000) { viewModel(data, flowOf(data)).state.first { it.info != null } }

    protected fun viewModel(
        data: DetailedTransactionData,
        upstream: Flow<DetailedTransactionData?>,
    ): TransactionDetailVM {
        val details = mockk<GetTransactionDetailByIdUseCase> {
            every { observe(data.transaction.id.txIdString()) } returns upstream
        }
        val vm = TransactionDetailVM(
            getTransactionDetailById = details,
            markTxMemoAsRead = readMemo,
            transactionDetailArgs = TransactionDetailArgs(data.transaction.id.txIdString()),
            copyToClipboard = clipboard,
            navigationRouter = router,
            sendTransactionAgain = mockk(relaxed = true),
            setTransactionBookmark = mockk(relaxed = true),
            mapper = CommonTransactionDetailMapper(),
            getSwapMessage = SwapSupportMapper(),
            refresh = refresh,
        )
        vm.captureDetailVisit = { "details" to { true } }
        store.put("detail", vm)
        return vm
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class TransactionDetailVMTest : TransactionDetailFixture() {
    @Test
    fun minedReceiptOnlyRequestsMissingDetailsAfterAnExplicitCurrentTap() = runTest(dispatcher) {
        every { overview.minedHeight } returns cash.z.ecc.android.sdk.model.BlockHeight.new(1_000_000L)
        every { overview.raw } returns null
        val account = AccountUuid.new(ByteArray(16) { 1 })
        val receipt = data(sent.copy(accountUuid = account)).copy(
            recipient = WalletAddress.Unified.new("fixture-deposit")
        )
        val source = MutableStateFlow<DetailedTransactionData?>(receipt)
        val vm = viewModel(receipt, source)
        backgroundScope.launch { vm.state.collect {} }
        val initial = vm.state.first { it.info != null }
        assertEquals(stringRes(R.string.private_receipt_missing), initial.receiptRefresh?.notice)
        assertEquals(stringRes(R.string.transactionHistory_saveAddress), initial.primaryButton?.text)
        assertEquals(stringRes(R.string.annotation_addArticle), initial.secondaryButton?.text)
        val request = assertNotNull(initial.receiptRefresh).button
        vm.captureDetailVisit = { "detail" to { false } }
        request.onClick()
        runCurrent()
        coVerify(exactly = 0) { refresh.refreshReceipt(any(), any(), any()) }
        vm.captureDetailVisit = { "detail" to { true } }
        request.onClick()
        request.onClick()
        runCurrent()
        assertEquals(stringRes(R.string.private_tx_requested), vm.state.value.receiptRefresh?.notice)
        assertEquals(stringRes(R.string.transactionHistory_saveAddress), vm.state.value.primaryButton?.text)
        val other = AccountUuid.new(ByteArray(16) { 2 })
        source.value = data(sent.copy(accountUuid = other, recipient = null))
        runCurrent()
        assertEquals(stringRes(R.string.private_receipt_missing), vm.state.value.receiptRefresh?.notice)
        assertTrue(assertNotNull(vm.state.value.receiptRefresh).button.isEnabled)
        val resolved = mockk<TransactionOverview> {
            every { minedHeight } returns null
            every { zip318Kind } returns Zip318Kind.NOT_CLASSIFIED
        }
        source.value = receipt.copy(transaction = sent.copy(accountUuid = account, overview = resolved))
        runCurrent()
        assertNull(vm.state.value.receiptRefresh)
        request.onClick()
        runCurrent()
        coVerify(exactly = 1) {
            refresh.refreshReceipt(sent.id.txIdString(), TransactionNoteOwner(account, 0L), any())
        }
    }

    @Test
    fun partialMetadataNeverOffersAnOldDepositForSavingCopyingOrRepeat() = runTest(dispatcher) {
        val ordinary = data(sent.copy(canRepeatPayment = true)).copy(
            recipient = WalletAddress.Transparent.new("fixture-deposit")
        )
        assertTrue(ordinary.canSendAgain)
        val partial = ordinary.copy(metadata = ordinary.metadata.copy(incompleteRead = true, noteOwner = null))
        assertFalse(partial.canSendAgain)
        for (record in listOf(partial, partial.copy(contact = mockk()))) {
            val receipt = state(record)
            val info = assertIs<SendShieldedState>(receipt.info)
            assertNull(info.address)
            assertNull(info.contact)
            assertNull(info.onTransactionAddressClick)
            assertNull(receipt.secondaryButton)
            assertNull(receipt.bookmarkButton)
            assertEquals(stringRes(R.string.transaction_retry_details), receipt.primaryButton?.text)
        }
    }

    @Test
    fun missingDetailsOfferOnlyReloadUntilTheLinkedSwapIsKnown() = runTest(dispatcher) {
        val payment = data(sent, swapMetadata(SwapStatus.INCOMPLETE_DEPOSIT))
        var attempts = 0
        val vm = viewModel(payment, kotlinx.coroutines.flow.flow {
            if (++attempts == 1) kotlinx.coroutines.awaitCancellation()
            emit(payment)
        })
        backgroundScope.launch { vm.state.collect {} }
        advanceTimeBy(15_001L)
        val delayed = vm.state.value
        assertNull(delayed.info)
        assertNull(delayed.secondaryButton)
        assertNull(delayed.bookmarkButton)
        val retry = assertNotNull(delayed.primaryButton)
        assertEquals(stringRes(R.string.transaction_retry_details), retry.text)
        vm.captureDetailVisit = { "details" to { false } }
        retry.onClick()
        runCurrent()
        assertEquals(1, attempts)
        vm.captureDetailVisit = { "details" to { true } }
        retry.onClick()
        retry.onClick()
        runCurrent()
        assertIs<SendSwapState>(vm.state.value.info)
        retry.onClick()
        runCurrent()
        assertEquals(2, attempts)
    }

    @Test
    fun disappearingTransactionClearsDetailsAndActions() = runTest(dispatcher) {
        val initial = data(sent).copy(memos = listOf("synthetic"))
        val source = MutableStateFlow<DetailedTransactionData?>(initial)
        val vm = viewModel(initial, source)
        backgroundScope.launch { vm.state.collect {} }
        val original = withTimeout(10_000) { vm.state.first { it.info != null } }
        val retained = assertIs<SendShieldedState>(original.info)
        source.value = null
        val cleared = withTimeout(10_000) { vm.state.first { it.info == null } }
        retained.onTransactionIdClick()
        assertNotNull(retained.memo.memos).single().onClick()
        verify(exactly = 0) { clipboard(any()) }
        assertEquals(null, cleared.bookmarkButton)
        assertEquals(null, cleared.primaryButton)
    }

    @Test
    fun ordinarySentDetailKeepsLocalAmountFeeAndTransactionId() = runTest(dispatcher) {
        val state = state(data(sent))
        assertEquals(stringRes(R.string.transaction_sent), state.header.title)
        assertEquals(stringRes(sent.amount, HIDDEN), state.header.amount)
        val info = assertIs<SendShieldedState>(state.info)
        assertNull(info.address)
        assertNull(info.onTransactionAddressClick)
        assertFalse(info.isPending)
        assertEquals(stringRes(Zatoshi(10_000)), info.fee)
        assertEquals(stringResByTransactionId(sent.id.txIdString(), abbreviated = false), info.transactionId)
        assertNull(state.errorFooter)
        assertNull(state.infoFooter)
        assertEquals(listOf(sent.id.txIdString()), state.explorerLinks.map { it.transactionId })

        info.onTransactionIdClick()
        verify(exactly = 1) { clipboard(value = sent.id.txIdString()) }
    }

    @Test
    fun missingSendFeeDoesNotClaimAnUpperBound() = runTest(dispatcher) {
        val info = assertIs<SendShieldedState>(state(data(sent.copy(fee = null))).info)
        assertEquals(stringRes(R.string.transaction_detail_fee_unavailable), info.fee)
    }

    @Test
    fun transparentReceiptCanRecoverBeforeOfferingSendAgain() = runTest(dispatcher) {
        val complete = data(sent.copy(canRepeatPayment = true)).copy(
            recipient = WalletAddress.Transparent.new("fixture-deposit"),
            contact = mockk { every { name } returns "fixture" },
        )
        val initial = complete.copy(memos = null, memoRetry = reload)
        val source = MutableStateFlow<DetailedTransactionData?>(initial)
        val vm = viewModel(initial, source)
        vm.captureDetailVisit = { "details" to { true } }
        backgroundScope.launch { vm.state.collect {} }
        val retry = assertNotNull(vm.state.first { it.info != null }.primaryButton)
        assertEquals(stringRes(R.string.transaction_retry_details), retry.text)
        retry.onClick()
        verify(exactly = 1) { reload.requestReload() }
        source.value = complete
        vm.state.first { it.primaryButton?.text == stringRes(R.string.transactionHistory_sendAgain) }
        retry.onClick()
        verify(exactly = 1) { reload.requestReload() }
        assertNull(state(initial.copy(transaction = sent)).primaryButton)
    }

    @Test
    fun retryNeedsAnOpenReceiptAndTheSameFailure() = runTest(dispatcher) {
        val initial = data(sent).copy(memos = null, memoRetry = reload)
        val source = MutableStateFlow<DetailedTransactionData?>(initial)
        val vm = viewModel(initial, source)
        backgroundScope.launch { vm.state.collect {} }
        val info = assertIs<SendShieldedState>(vm.state.first { it.info != null }.info)
        val retry = requireNotNull(info.memo.onRetry)
        vm.captureDetailVisit = { "details" to { false } }
        retry()
        verify(exactly = 0) { reload.requestReload() }
        vm.captureDetailVisit = { "details" to { true } }
        retry()
        source.value = data(sent)
        vm.state.first { (it.info as? SendShieldedState)?.memo?.onRetry == null }
        retry()
        verify(exactly = 1) { reload.requestReload() }
    }

    @Test
    fun onlyUnreadMemosForTheDisplayedAccountTriggerAWrite() = runTest(dispatcher) {
        val account = AccountUuid.new(ByteArray(16) { 3 })
        val received = ReceiveTransaction.Success(
            TransactionId.new(ByteArray(32) { 2 }), Zatoshi(123_000_000), Instant.EPOCH,
            1, emptyList(), overview, null, account
        )
        val output = mockk<cash.z.ecc.android.sdk.model.TransactionOutput> {
            every { pool } returns cash.z.ecc.android.sdk.model.TransactionPool.ORCHARD
        }
        val seen = data(received.copy(transactionOutputs = listOf(output))).copy(memos = listOf("memo"))
        val unread = seen.metadata.copy(isRead = false)
        val writable = state(seen.copy(metadata = unread.copy(incompleteRead = true)))
        assertEquals(unread.noteOwner, writable.unreadMemoOwner)
        assertNotNull(writable.bookmarkButton)
        assertNotNull(writable.secondaryButton)
        val other = TransactionNoteOwner(AccountUuid.new(ByteArray(16) { 4 }), 0L)
        val noMemo = received.copy(transactionOutputs = listOf(output), memoCount = 0)
        assertNull(state(seen.copy(metadata = unread, transaction = noMemo)).unreadMemoOwner)
        assertNull(state(seen).unreadMemoOwner)
        assertNull(state(seen.copy(metadata = unread.copy(noteOwner = other))).unreadMemoOwner)
        assertNull(state(seen.copy(metadata = unread, memos = emptyList())).unreadMemoOwner)
        val publicOutput = mockk<cash.z.ecc.android.sdk.model.TransactionOutput> {
            every { pool } returns cash.z.ecc.android.sdk.model.TransactionPool.TRANSPARENT
        }
        val publicData = seen.copy(transaction = received.copy(transactionOutputs = listOf(publicOutput)))
        assertNull(state(publicData.copy(metadata = unread)).unreadMemoOwner)
        val loaded = seen.copy(metadata = unread)
        val source = MutableStateFlow<DetailedTransactionData?>(loaded.copy(memos = null))
        val vm = viewModel(loaded, source)
        backgroundScope.launch { vm.state.collect {} }
        val loading = vm.state.first { it.info != null }
        assertNull(loading.unreadMemoOwner)
        source.value = loaded
        val owner = requireNotNull(vm.state.first { it.unreadMemoOwner != null }.unreadMemoOwner)
        vm.captureDetailVisit = { "details" to { false } }
        vm.markDisplayedMemo(owner)
        vm.captureDetailVisit = { "details" to { true } }
        vm.markDisplayedMemo(other)
        coVerify(exactly = 0) { readMemo(any(), any()) }
        vm.markDisplayedMemo(owner)
        source.value = null
        vm.state.first { it.info == null }
        vm.markDisplayedMemo(owner)
        coVerify(exactly = 1) { readMemo(received.id.txIdString(), TransactionNoteOwner(account, 0L)) }
    }

    @Test
    fun missingOutputsKeepAnIndependentlyLoadedMemoOrItsRetry() = runTest(dispatcher) {
        val received = ReceiveTransaction.Success(
            TransactionId.new(ByteArray(32) { 2 }), Zatoshi(123_000_000), Instant.EPOCH,
            1, emptyList(), overview, null, AccountUuid.new(ByteArray(16) { 3 })
        )
        val detail = data(received)
        val unread = detail.metadata.copy(isRead = false)
        val failed = state(detail.copy(metadata = unread, memos = null, memoRetry = reload))
        assertNotNull(assertIs<ReceiveShieldedState>(failed.info).memo.onRetry)
        assertNull(failed.unreadMemoOwner)
        val loaded = state(detail.copy(metadata = unread, memos = listOf("memo")))
        val messages = assertNotNull(assertIs<ReceiveShieldedState>(loaded.info).memo.memos)
        assertEquals(stringRes("memo"), messages.single().content)
        assertEquals(requireNotNull(unread.noteOwner), loaded.unreadMemoOwner)
        val unknown = detail.copy(transaction = received.copy(memoCount = 0), metadata = unread)
        val retry = state(unknown.copy(memos = null, memoRetry = reload))
        assertNotNull(assertIs<ReceiveShieldedState>(retry.info).memo.onRetry)
        val available = state(unknown.copy(memos = listOf("memo")))
        assertEquals(1, assertIs<ReceiveShieldedState>(available.info).memo.memos?.size)
        assertNull(available.unreadMemoOwner)
    }

    @Test
    fun ordinaryReceivedDetailUsesTheLocalReceiptWithoutSwapControls() = runTest(dispatcher) {
        val received = ReceiveTransaction.Success(
            TransactionId.new(ByteArray(32) { 2 }), Zatoshi(123_000_000), Instant.EPOCH,
            0, emptyList(), overview, null, AccountUuid.new(ByteArray(16) { 3 })
        )
        val state = state(data(received))
        assertEquals(stringRes(R.string.transaction_received), state.header.title)
        assertEquals(stringRes(received.amount, HIDDEN), state.header.amount)
        val info = assertIs<ReceiveTransparentState>(state.info)
        assertFalse(info.isPending)
        assertEquals(stringResByTransactionId(received.id.txIdString(), abbreviated = false), info.transactionId)
        assertNull(state.primaryButton)
        assertNull(state.errorFooter)
        assertNotNull(state.secondaryButton).onClick()
        verify(exactly = 1) {
            router.forward(TransactionNote(received.id.txIdString(), "03".repeat(16), 0L))
        }
    }

    @Test
    fun localSendFailureRemainsALocalTransactionFailure() = runTest(dispatcher) {
        val failed = SendTransaction.Failed(
            sent.id, sent.amount, null, 0, sent.fee, emptyList(), overview, sent.recipient
        )
        val rejected = failed.copy(rejection = cash.z.ecc.android.sdk.model.SubmitRejection.INVALID)
        val refused = state(data(rejected))
        assertEquals(stringRes(R.string.rejected_invalid), refused.header.title)
        val info = assertIs<SendShieldedState>(refused.info)
        assertEquals(true, info.isPending)
        assertEquals(stringRes(R.string.swapAndPay_status_failed), info.completedTimestamp)
        assertFalse(data(rejected).canSendAgain)
        val state = state(data(failed))
        assertEquals(stringRes(R.string.transaction_history_sending_failed), state.header.title)
        assertEquals(stringRes(failed.amount, HIDDEN), state.header.amount)
        assertIs<SendShieldedState>(state.info)
        assertNull(state.errorFooter)
        assertNull(state.primaryButton)
    }

    @Test
    fun ambiguousOrReconstructedRecipientsAreLabelledWithoutOfferingSaveAddress() = runTest(dispatcher) {
        for (kind in listOf(RecipientKind.MULTIPLE, RecipientKind.WALLET_ADDRESS)) {
            val initial = data(sent.copy(recipientKind = kind)).copy(recipient = WalletAddress.Unified.new("fixture"))
            val receipt = state(initial)
            assertEquals(kind, assertIs<SendShieldedState>(receipt.info).recipientKind)
            assertNull(receipt.primaryButton)
        }
    }

    @Test
    fun saveResolvedAddressRequiresTheSameTransactionAtDelivery() = runTest(dispatcher) {
        val initial = data(sent).copy(recipient = WalletAddress.Unified.new("fixture-deposit"))
        assertNull(state(initial.copy(contactLoaded = false)).primaryButton)
        val source = MutableStateFlow<DetailedTransactionData?>(initial)
        val vm = viewModel(initial, source)
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(commands)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "details" }
        vm.captureDetailVisit = { "details" to { true } }
        backgroundScope.launch { vm.state.collect {} }
        val state = withTimeout(10_000) { vm.state.first { it.info != null } }
        val save = assertNotNull(state.primaryButton)
        assertEquals(stringRes(R.string.transactionHistory_saveAddress), save.text)
        save.onClick()
        val command = assertIs<NavigationCommand.FromEntry>(commands.single()(entry))
        val delivered = assertIs<NavigationCommand.Forward>(command.resolve(entry))
        assertEquals(listOf(AddZashiABContactArgs("fixture-deposit")), delivered.routes)
        save.onClick()
        val delayed = assertIs<NavigationCommand.FromEntry>(commands.last()(entry))
        source.value = null
        withTimeout(10_000) { vm.state.first { it.info == null } }
        assertNull(delayed.resolve(entry))
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class SwapTransactionDetailVMTest : TransactionDetailFixture() {
    @Test
    fun savedSwapWithoutProviderDataStillProtectsTheDeposit() = runTest(dispatcher) {
        val payment = data(sent, swapMetadata(SwapStatus.PENDING)).copy(
            recipient = WalletAddress.Unified.new("fixture-deposit")
        )
        val detail = state(payment)
        assertEquals(
            stringResByAddress("fixture-deposit", Ellipsize.NONE),
            assertIs<SendSwapState>(detail.info).depositAddress
        )
        assertNull(detail.primaryButton)
        assertFalse(payment.canSendAgain)
    }

    @Test
    fun completedSwapDoesNotWaitForAnUnavailableFee() = runTest(dispatcher) {
        val destination = SwapCatalogTestFixture.externalAssets.first()
        val zec = SwapCatalogTestFixture.nativeZec
        val metadata = swapMetadata(
            SwapStatus.SUCCESS, SwapCatalogTestFixture.simple(zec), SwapCatalogTestFixture.simple(destination)
        )
        val swap = SwapQuoteStatusData(status(SwapStatus.SUCCESS, zec, destination), isLoading = false)
        val detail = state(data(sent.copy(fee = null), metadata, swap))
        val info = assertIs<SendSwapState>(detail.info)
        assertEquals(stringResByAddress("fixture-recipient", Ellipsize.NONE), info.recipientAddress)
        assertEquals(stringRes(R.string.transaction_detail_fee_unavailable), info.totalFees)
        assertNull(info.donationBasisZec)
    }

    @Test
    fun failedAndExpiredCrossPayKeepTheirStatusAndIconOffline() = runTest(dispatcher) {
        for (outcome in listOf(SwapStatus.FAILED, SwapStatus.EXPIRED)) {
            val saved = swapMetadata(outcome).copy(mode = SwapMode.EXACT_OUTPUT)
            val offline = SwapQuoteStatusData(isLoading = false, error = IllegalStateException(), savedMetadata = saved)
            val detail = state(data(sent, saved, offline))
            assertEquals(outcome, assertIs<SendSwapState>(detail.info).status)
            assertEquals(imageRes(R.drawable.ic_transaction_pay_failed), detail.header.icons[1])
        }
    }

    @Test
    fun olderPaymentWithoutOutputVerificationIsNotPaidOffline() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.PENDING).copy(
            mode = SwapMode.EXACT_OUTPUT, recordedStatus = null, unverifiedPayment = true
        )
        val detail = state(data(sent, saved, SwapQuoteStatusData(isLoading = false, savedMetadata = saved)))
        val label = stringRes(R.string.private_payment_unverified)
        assertEquals(label, detail.header.title)
        assertEquals(label, assertIs<SendSwapState>(detail.info).pendingLabel)
    }

    @Test
    fun linkedOutgoingSwapKeepsItsSavedRefundOffline() = runTest(dispatcher) {
        val metadata = swapMetadata(SwapStatus.REFUNDED).copy(refund = BigDecimal("0.00123"))
        val offline = SwapQuoteStatusData(isLoading = false, error = IllegalStateException(), savedMetadata = metadata)
        val idle = state(data(sent, metadata, offline.copy(error = null)))
        assertEquals(stringRes(R.string.private_original_payment), idle.header.title)
        assertEquals(stringRes(sent.amount, HIDDEN), idle.header.amount)
        assertEquals(stringRes(R.string.private_refresh_swap), assertNotNull(idle.primaryButton).text)
        val info = assertIs<SendSwapState>(state(data(sent, metadata, offline)).info)
        assertEquals(SwapStatus.REFUNDED, info.status)
        assertNotNull(info.refundedAmount)
    }

    @Test
    fun serviceOutageKeepsTheSavedIncompleteDepositAndItsRefreshActionTogether() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.INCOMPLETE_DEPOSIT)
        val outage = mockk<io.ktor.client.plugins.ResponseException> {
            every { response.status } returns io.ktor.http.HttpStatusCode.ServiceUnavailable
        }
        val offline = SwapQuoteStatusData(isLoading = false, error = outage)
        val receipt = state(data(sent, saved, offline))
        val info = assertIs<SendSwapState>(receipt.info)
        assertEquals(SwapStatus.INCOMPLETE_DEPOSIT, info.status)
        assertTrue(info.isSavedStatus)
        assertNotNull(info.message)
        val refresh = assertNotNull(receipt.primaryButton)
        assertEquals(stringRes(R.string.private_refresh_swap), refresh.text)
        refresh.onClick()
        verify(exactly = 1) { reload.requestReload() }
        val unrelated = state(data(sent, saved.copy(depositAddress = "other"), offline))
        assertNull(assertIs<SendSwapState>(unrelated.info).message)
        assertNull(unrelated.primaryButton)
    }

    @Test
    fun unavailableOutgoingProviderKeepsLocalFundingDetailsAndRetriesLookup() = runTest(dispatcher) {
        val state = state(
            data(
                sent,
                swapMetadata(SwapStatus.PENDING),
                SwapQuoteStatusData(
                    isLoading = false,
                    error = IllegalStateException("fixture-provider-unavailable")
                )
            )
        )
        assertEquals(stringRes(R.string.swapStatus_swapping), state.header.title)
        assertEquals(stringRes(sent.amount, HIDDEN), state.header.amount)
        val info = assertIs<SendSwapState>(state.info)
        assertNull(info.depositAddress)
        assertNull(info.status)
        assertNull(info.message)
        assertEquals(stringRes(Zatoshi(10_000)), info.totalFees)
        assertEquals(stringResByTransactionId(sent.id.txIdString(), abbreviated = false), info.transactionId)
        assertNull(info.donationBasisZec)
        assertNotNull(state.errorFooter)
        assertEquals(listOf(sent.id.txIdString()), state.explorerLinks.map { it.transactionId })
        assertEquals(
            stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
            state.primaryButton?.text
        )

        info.onTransactionIdClick()
        verify(exactly = 1) { clipboard(value = sent.id.txIdString()) }
        assertNotNull(state.primaryButton).onClick()
        verify(exactly = 1) { reload.requestReload() }
        verify(exactly = 0) { router.forward(any()) }
    }

    @Test
    fun outgoingSwapsKeepLocalFundingDetailsAndRecoverAfterAProviderOutage() = runTest(dispatcher) {
        val zec = SwapCatalogTestFixture.nativeZec
        for (destination in SwapCatalogTestFixture.externalAssets) {
            val assetId = destination.assetId
            var reloadRequests = 0
            val reloadHandle = mockk<ReloadHandle> {
                every { requestReload() } answers { reloadRequests += 1 }
            }
            val metadata = swapMetadata(
                SwapStatus.PENDING,
                SwapCatalogTestFixture.simple(zec),
                SwapCatalogTestFixture.simple(destination),
            )
            val unavailable = data(
                sent,
                metadata,
                SwapQuoteStatusData(isLoading = false, error = IllegalStateException("fixture-provider-unavailable")),
            ).copy(reloadHandle = reloadHandle)
            val upstream = MutableStateFlow(unavailable)
            val vm = viewModel(unavailable, upstream)
            val failedRefresh = assertNotNull(
                withTimeoutOrNull(10_000) { vm.state.first { it.info != null } },
                assetId,
            )

            assertLocalFunding(failedRefresh, assetId)
            val savedInfo = assertIs<SendSwapState>(failedRefresh.info, assetId)
            assertNull(savedInfo.status, assetId)
            assertNull(savedInfo.donationBasisZec, assetId)
            assertNotNull(failedRefresh.errorFooter, assetId)
            val retry = assertNotNull(failedRefresh.primaryButton, assetId)
            assertEquals(
                stringRes(co.electriccoin.zcash.ui.design.R.string.disconnectHWWallet_tryAgain),
                retry.text,
                assetId,
            )
            retry.onClick()
            assertEquals(1, reloadRequests, assetId)

            val fresh = status(SwapStatus.SUCCESS, zec, destination)
            upstream.value = unavailable.copy(swap = SwapQuoteStatusData(fresh, isLoading = false))
            val recovered = assertNotNull(
                withTimeoutOrNull(10_000) {
                    vm.state.first { (it.info as? SendSwapState)?.status == SwapStatus.SUCCESS }
                },
                assetId,
            )

            assertLocalFunding(recovered, assetId)
            val liveInfo = assertIs<SendSwapState>(recovered.info, assetId)
            assertNull(assertNotNull(liveInfo.quoteHeader.from, assetId).smallIcon, assetId)
            val quoteDestination = assertNotNull(liveInfo.quoteHeader.to, assetId)
            assertEquals(destination.tokenIcon, quoteDestination.bigIcon, assetId)
            assertEquals(destination.chainIcon, quoteDestination.smallIcon, assetId)
            assertEquals(stringRes(destination.tokenTicker), quoteDestination.token, assetId)
            assertEquals(stringResByNumber(fresh.amountOutFormatted), quoteDestination.amount, assetId)
            assertNull(recovered.errorFooter, assetId)
            assertNull(recovered.primaryButton, assetId)
            store.clear()
        }
        verify(exactly = 0) { router.forward(any()) }
    }

    @Test
    fun outgoingRefundReplacesGenericAdviceButKeepsPaymentWarnings() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.REFUNDED).copy(
            approvedRefundHash = co.electriccoin.zcash.ui.common.repository.paymentRecipientHash("fresh")
        )
        val base = status(SwapStatus.REFUNDED, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        val report = object : SwapQuoteStatus by base {
            override val refundAddress = DynamicSwapAddress("other")
        }
        val receipt = data(sent, saved, SwapQuoteStatusData(report, false))
        val info = assertIs<SendSwapState>(state(receipt).info)
        assertNotNull(info.refundWarning)
        assertTrue(info.showQuoteInDetails)
        assertNull(info.statusMessage)
        val offline = saved.copy(recordedStatus = SwapStatus.PROCESSING, payoutUnconfirmed = true,
            refundAddressConflict = true, refund = BigDecimal.ONE)
        val unresolved = assertIs<SendSwapState>(state(data(sent, offline)).info)
        assertNotNull(unresolved.refundWarning)
        assertEquals(stringRes(R.string.private_payout_unconfirmed), unresolved.statusMessage?.title)
    }

    @Test
    fun outgoingRefundMismatchSurvivesOfflineAndClearsOnCorrection() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.SUCCESS).copy(
            approvedRefundHash = co.electriccoin.zcash.ui.common.repository.paymentRecipientHash("fresh")
        )
        val base = status(SwapStatus.SUCCESS, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        fun report(address: String) = SwapQuoteStatusData(
            object : SwapQuoteStatus by base {
                override val refundedFormatted = BigDecimal.ONE
                override val refundAddress = DynamicSwapAddress(address)
            },
            false,
        )
        val warning = stringRes(R.string.private_refund_conflict)
        val conflict = saved.copy(refundAddressConflict = true, refund = BigDecimal.ONE)
        for (receipt in listOf(data(sent, saved, report("other")), data(sent, conflict))) {
            val screen = state(receipt)
            val info = assertIs<SendSwapState>(screen.info)
            assertEquals(warning, info.refundWarning?.title)
            assertNotNull(info.diagnostics)
            assertNull(info.donationBasisZec)
            assertEquals(stringRes(R.string.private_refresh_swap), screen.primaryButton?.text)
        }
        for (receipt in listOf(
            data(sent, conflict, report("fresh")),
            data(sent, saved.copy(depositAddress = "other"), report("other")),
            data(sent, saved.copy(approvedRefundHash = null), report("other")),
        )) {
            assertNull(assertIs<SendSwapState>(state(receipt).info).refundWarning)
        }
    }

    @Test
    fun processingSupportRequiresTheSameDetailWhenNavigationArrives() = runTest(dispatcher) {
        val remote = status(SwapStatus.PROCESSING, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        val initial = data(sent, swapMetadata(SwapStatus.PROCESSING), SwapQuoteStatusData(remote, false))
        val vm = viewModel(initial, flowOf(initial))
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(commands)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "details" }
        var visible = true
        vm.captureDetailVisit = { "details" to { visible } }
        backgroundScope.launch { vm.state.collect {} }
        val screen = withTimeout(10_000) { vm.state.first { it.info != null } }
        assertNotNull(screen.primaryButton).onClick()
        val route = assertIs<NavigationCommand.FromEntry>(commands.single()(entry))
        assertEquals(
            listOf(SwapSupportArgs("fixture-deposit")),
            assertIs<NavigationCommand.Forward>(route.resolve(entry)).routes
        )
        visible = false
        assertNull(route.resolve(entry))
    }

    @Test
    fun oldProcessingReceiptKeepsHelpOfflineWithoutAnInactivityClaim() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.PROCESSING)
        val offline = SwapQuoteStatusData(isLoading = false, error = IllegalStateException("offline"))
        val info = assertIs<SendSwapState>(state(data(sent, saved, offline)).info)
        assertNotNull(info.diagnostics)
        assertNull(info.message)
        val recent = saved.copy(lastDatedReport = java.time.Instant.now())
        assertNull(assertIs<SendSwapState>(state(data(sent, recent, offline)).info).diagnostics)
    }

    @Test
    fun savedDiagnosticsRequireTheSameFundingTransactionAndVisit() = runTest(dispatcher) {
        val saved = swapMetadata(SwapStatus.REFUNDED)
        val offline = SwapQuoteStatusData(isLoading = false, error = IllegalStateException("offline"))
        val initial = data(sent, saved, offline)
        val mismatch = data(sent, saved.copy(depositAddress = "other"), offline)
        assertNull(assertIs<SendSwapState>(state(mismatch).info).diagnostics)
        val source = MutableStateFlow<DetailedTransactionData?>(initial)
        val vm = viewModel(initial, source)
        val commands = mutableListOf<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(commands)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "details" }
        backgroundScope.launch { vm.state.collect {} }
        val screen = withTimeout(10_000) { vm.state.first { it.info != null } }
        assertNotNull(assertIs<SendSwapState>(screen.info).diagnostics).onClick()
        val route = assertIs<NavigationCommand.FromEntry>(commands.single()(entry))
        val delivered = assertIs<NavigationCommand.Forward>(route.resolve(entry))
        assertEquals(listOf(SwapSupportArgs("fixture-deposit")), delivered.routes)
        source.value = null
        withTimeout(10_000) { vm.state.first { it.info == null } }
        assertNull(route.resolve(entry))
    }

    @Test
    fun aFailedPollLetsUsersRefreshTheLastPendingReport() = runTest(dispatcher) {
        val report = status(SwapStatus.PENDING, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        val fresh = SwapQuoteStatusData(report, isLoading = false)
        val initial = data(sent, swapMetadata(SwapStatus.PENDING), fresh)
        assertNull(state(initial).primaryButton)
        val stale = state(initial.copy(swap = fresh.copy(error = java.io.IOException())))
        assertNotNull(stale.errorFooter)
        val refresh = assertNotNull(stale.primaryButton)
        assertEquals(stringRes(R.string.private_refresh_swap), refresh.text)
        refresh.onClick()
        verify(exactly = 1) { reload.requestReload() }
    }

    @Test
    fun incompleteOutgoingDepositCanRefreshAfterPollingFails() = runTest(dispatcher) {
        val report = status(
            SwapStatus.INCOMPLETE_DEPOSIT, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset()
        )
        val stale = SwapQuoteStatusData(report, isLoading = false, error = IllegalStateException("unavailable"))
        val screen = state(data(sent, swapMetadata(SwapStatus.PENDING), stale))
        val button = assertNotNull(screen.primaryButton)
        assertNotNull(assertIs<SendSwapState>(screen.info).diagnostics)
        assertEquals(stringRes(R.string.private_refresh_swap), button.text)
        button.onClick()
        verify(exactly = 1) { reload.requestReload() }
    }

    @Test
    fun failedFundingUsesTheSameOutcomeInTheHeaderAndBadge() = runTest(dispatcher) {
        val rejected = SendTransaction.Failed(
            sent.id, sent.amount, null, 0, sent.fee, emptyList(), overview, sent.recipient,
            rejection = cash.z.ecc.android.sdk.model.SubmitRejection.INVALID
        )
        for (reported in listOf(SwapStatus.PENDING, SwapStatus.REFUNDED)) {
            val remote = status(reported, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
            val data = data(rejected, swapMetadata(SwapStatus.PENDING), SwapQuoteStatusData(remote, false))
            val screen = state(data)
            val info = assertIs<SendSwapState>(screen.info)
            assertFalse(info.isPending)
            assertNull(screen.infoFooter)
            if (reported == SwapStatus.PENDING) {
                val pending = state(data.copy(transaction = sent))
                assertEquals(stringRes(R.string.deposits_info), pending.infoFooter)
                assertEquals(SwapStatus.FAILED, info.status)
                assertEquals(stringRes(R.string.swapStatus_swapFailed), screen.header.title)
            } else {
                assertEquals(SwapStatus.REFUNDED, info.status)
            }
        }
    }

    @Test
    fun linkedPayoutShowsCheckProgressWithoutHidingTheWarning() = runTest(dispatcher) {
        val report = status(SwapStatus.SUCCESS, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        val warning = co.electriccoin.zcash.ui.common.model.UnconfirmedPayout(report, BigDecimal.ONE)
        val checking = SwapQuoteStatusData(warning, false).beginPayoutCheck()
        val initial = data(sent, swapMetadata(SwapStatus.PROCESSING), checking)
        val pending = state(initial)
        assertEquals(stringRes(R.string.private_swap_refreshing), pending.infoFooter)
        assertFalse(assertNotNull(pending.primaryButton).isEnabled)
        val done = state(initial.copy(swap = checking.finishPayoutCheck()))
        assertNotNull(done.infoFooter)
        assertNotNull(assertIs<SendSwapState>(done.info).message)
        assertTrue(assertNotNull(done.primaryButton).isEnabled)
    }

    @Test
    fun providerFailureKeepsDiagnosticsAndRefreshesWithoutSendingAgain() = runTest(dispatcher) {
        val remote = status(SwapStatus.FAILED, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        val initial = data(sent, swapMetadata(SwapStatus.FAILED), SwapQuoteStatusData(remote, false))
        val upstream = MutableStateFlow(initial)
        val vm = viewModel(initial, upstream)
        val state = withTimeout(10_000) { vm.state.first { it.info != null } }
        assertEquals(stringRes(R.string.swapStatus_swapFailed), state.header.title)
        assertEquals(stringRes(sent.amount, HIDDEN), state.header.amount)
        val info = assertIs<SendSwapState>(state.info)
        assertEquals(SwapStatus.FAILED, info.status)
        assertEquals(stringRes(R.string.swapAndPay_failedTitle), info.message?.title)
        assertNull(info.donationBasisZec)
        assertNull(state.errorFooter)
        assertEquals(stringRes(R.string.reportSwap_title), assertNotNull(info.diagnostics).text)
        val refresh = assertNotNull(state.primaryButton)
        assertEquals(stringRes(R.string.private_refresh_swap), refresh.text)
        refresh.onClick()
        verify(exactly = 0) { router.forward(any()) }
        verify(exactly = 1) { reload.requestReload() }
        assertFalse(info.isSavedStatus)
        upstream.value = initial.copy(swap = SwapQuoteStatusData())
        val loading = withTimeout(10_000) { vm.state.first { it.infoFooter != null } }
        assertEquals(stringRes(R.string.private_swap_refreshing), loading.infoFooter)
        assertTrue(assertIs<SendSwapState>(loading.info).isSavedStatus)
        upstream.value = initial.copy(swap = SwapQuoteStatusData(isLoading = false, error = IllegalStateException()))
        val offline = withTimeout(10_000) { vm.state.first { it.errorFooter != null } }
        assertNull(offline.infoFooter)
        assertTrue(assertIs<SendSwapState>(offline.info).isSavedStatus)
        assertNotNull(offline.primaryButton).onClick()
        verify(exactly = 2) { reload.requestReload() }
        val fresh = status(SwapStatus.REFUNDED, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset())
        upstream.value = initial.copy(swap = SwapQuoteStatusData(fresh, false))
        val updated = withTimeout(10_000) {
            vm.state.first { (it.info as? SendSwapState)?.status == SwapStatus.REFUNDED }
        }
        assertEquals(stringRes(R.string.private_original_payment), updated.header.title)
        assertFalse(assertIs<SendSwapState>(updated.info).isSavedStatus)
        assertNull(updated.errorFooter)
    }

    @Test
    fun linkedPaymentCopiesTheDestinationIdOnlyFromTheCurrentVisit() = runTest(dispatcher) {
        val id = "cd".repeat(32)
        val remote = status(
            SwapStatus.SUCCESS, SwapAssetTestFixture.zecAsset(), SwapAssetTestFixture.asset("ltc", "ltc")
        )
        val report = object : SwapQuoteStatus by remote {
            override val destinationTransactionIds = listOf(id)
        }
        val initial = data(sent, swapMetadata(SwapStatus.SUCCESS), SwapQuoteStatusData(report, false))
        val vm = viewModel(initial, flowOf(initial))
        backgroundScope.launch { vm.state.collect {} }
        val displayed = withTimeout(10_000) { vm.state.first { it.info != null } }
        val copy = displayed.explorerLinks.mapNotNull { it.onCopy }.single()
        copy()
        vm.captureDetailVisit = { "detail" to { false } }
        copy()
        verify(exactly = 1) { clipboard(id) }
    }
}
