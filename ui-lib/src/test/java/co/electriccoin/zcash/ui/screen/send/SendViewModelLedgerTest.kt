package co.electriccoin.zcash.ui.screen.send

import androidx.lifecycle.SavedStateHandle
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.datasource.PaymentDraft
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.maxMemo
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import io.mockk.every
import co.electriccoin.zcash.ui.common.usecase.CreateProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.PaymentReviewOrigin
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.SendStage
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A Ledger account now builds its proposal like any other, so a failure to create one lands on
 * the generic send-failure stage.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SendViewModelLedgerTest {
    @Test
    fun restoredFormNeverWaitsForAnOldProposal() {
        val scope = androidx.compose.runtime.saveable.SaverScope { true }
        with(SendStage.Saver) {
            assertEquals<SendStage?>(SendStage.Form, restore(checkNotNull(scope.save(SendStage.Proposing))))
            assertEquals<SendStage?>(SendStage.Form, restore(listOf("type", "proposing")))
            assertEquals<SendStage?>(SendStage.SendFailure, restore(checkNotNull(scope.save(SendStage.SendFailure))))
        }
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun anyOtherFailureStillLandsOnTheFailureStage() =
        runTest {
            val stages = mutableListOf<SendStage>()
            val vm =
                vm(
                    createProposal =
                        mockk<CreateProposalUseCase> {
                            coEvery { this@mockk.invoke(any(), any(), any()) } throws RuntimeException("boom")
                        },
                )

            val origin = PaymentReviewOrigin("send", mockk()) { true }
            val recipient = RecipientAddressState.new("recipient", AddressType.Unified)
            vm.onRecipientAddressChanged(recipient)
            val draft = mockk<ZecSend> { every { destination.address } returns recipient.address }
            vm.onCreateZecSendClick(draft, amountState(), recipient, origin, vm.formRevision) { stages += it }
            runCurrent()

            assertEquals(listOf<SendStage>(SendStage.SendFailure), stages)
        }

    @Test
    fun pendingOrReplacedRecipientCannotStartReview() = runTest {
        val proposal = mockk<CreateProposalUseCase>(relaxed = true)
        val vm = vm(proposal)
        val origin = PaymentReviewOrigin("send", mockk()) { true }
        val original = RecipientAddressState.new("original", AddressType.Unified)
        val pending = RecipientAddressState.new("pending")
        val draft = mockk<ZecSend> { every { destination.address } returns "original" }
        vm.onRecipientAddressChanged(pending)
        vm.onCreateZecSendClick(draft, amountState(), original, origin, vm.formRevision) {}
        every { draft.destination.address } returns "pending"
        vm.onCreateZecSendClick(draft, amountState(), pending, origin, vm.formRevision) {}
        vm.onRecipientAddressChanged(original)
        vm.onCreateZecSendClick(draft, amountState(), original, origin, vm.formRevision) {}
        runCurrent()
        coVerify(exactly = 0) { proposal(any(), any(), any()) }
    }

    @Test
    fun editRevokesSuspendedReviewAndRetainedClick() = runTest {
        val proposal = mockk<CreateProposalUseCase>()
        val captured = io.mockk.slot<PaymentReviewOrigin>()
        coEvery { proposal(any(), any(), capture(captured)) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val vm = vm(proposal)
        val recipient = RecipientAddressState.new("recipient", AddressType.Unified)
        vm.onRecipientAddressChanged(recipient)
        val draft = mockk<ZecSend> { every { destination.address } returns recipient.address }
        val origin = PaymentReviewOrigin("send", mockk()) { true }
        val rendered = vm.formRevision
        vm.onCreateZecSendClick(draft, amountState(), recipient, origin, rendered) {}
        runCurrent()
        vm.cancelReview(maxOnly = true)
        kotlin.test.assertTrue(captured.captured.isCurrent())
        kotlin.test.assertTrue(vm.preparingReview)
        vm.onAmountOrMemoEdited()
        runCurrent()
        kotlin.test.assertFalse(vm.preparingReview)
        kotlin.test.assertFalse(captured.captured.isCurrent())
        vm.onCreateZecSendClick(draft, amountState(), recipient, origin, rendered) {}
        runCurrent()
        coVerify(exactly = 1) { proposal(any(), any(), any()) }
    }

    @Test
    fun hidingBalancesWithdrawsPendingMaxAndRequiresAFreshTap() = runTest {
        val proposal = mockk<CreateProposalUseCase>()
        val requests = mutableListOf<PaymentReviewOrigin>()
        coEvery { proposal.open(any(), capture(requests)) } coAnswers { kotlinx.coroutines.awaitCancellation() }
        val vm = vm(proposal)
        val recipient = RecipientAddressState.new("recipient", AddressType.Transparent)
        val origin = PaymentReviewOrigin("send", mockk<ZodlAccount>()) { true }
        vm.onRecipientAddressChanged(recipient)
        fun tap(form: Any) = vm.reviewShieldedMax(recipient, MemoState.new(""), origin, form, { mockk() }) {}
        val initial = vm.formRevision
        tap(initial)
        runCurrent()
        kotlin.test.assertTrue(requests.single().isCurrent())
        vm.cancelReview(maxOnly = true)
        tap(initial)
        runCurrent()
        kotlin.test.assertFalse(requests.single().isCurrent())
        kotlin.test.assertFalse(vm.preparingReview)
        tap(vm.formRevision)
        runCurrent()
        assertEquals(2, requests.size)
        kotlin.test.assertTrue(requests.last().isCurrent())
        vm.cancelReview()
    }

    @Test
    fun maxRequiresAnEmptyPublicMemoAndTheRenderedForm() = runTest {
        val proposal = mockk<CreateProposalUseCase>()
        val captured = io.mockk.slot<PaymentReviewOrigin>()
        val draft = io.mockk.slot<PaymentDraft>()
        coEvery { proposal.open(capture(draft), capture(captured)) } coAnswers {
            kotlinx.coroutines.awaitCancellation()
        }
        val vm = vm(proposal)
        val recipient = RecipientAddressState.new("recipient", AddressType.Transparent)
        val origin = PaymentReviewOrigin("send", mockk<ZodlAccount>()) { true }
        vm.onRecipientAddressChanged(recipient)
        val rendered = vm.formRevision
        val oversized = MemoState.TooLong("x".repeat(513), 513)
        assertEquals(null, RecipientAddressState.new("shielded", AddressType.Unified).maxMemo(oversized))
        vm.reviewShieldedMax(recipient, oversized, origin, rendered, { mockk() }) {}
        runCurrent()
        coVerify(exactly = 0) { proposal.open(any(), any()) }
        fun tap() = vm.reviewShieldedMax(recipient, MemoState.new(""), origin, rendered, { mockk() }) {}
        tap()
        tap()
        runCurrent()
        val request = draft.captured as PaymentDraft.ShieldedMax
        assertEquals("", request.memo)
        assertEquals("recipient", request.address)
        vm.onAmountOrMemoEdited()
        tap()
        runCurrent()
        kotlin.test.assertFalse(captured.captured.isCurrent())
        coVerify(exactly = 1) { proposal.open(any(), any()) }
    }

    @Test
    fun pastedPaymentKeepsTheEntireRequestOnlyInMemoryAndNeedsACurrentTap() = runTest {
        val proposal = mockk<CreateProposalUseCase>(relaxed = true)
        val uri = "zcash:example?amount=1&memo=YWJj"
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(uri) } returns Zip321ParseUriValidation.Valid(
                uri,
                mockk { every { payments } returns listOf(
                    mockk { every { nonNegativeAmount?.toZecValueString() } returns "1" }
                ) },
            )
        }
        val saved = SavedStateHandle()
        val vm = vm(proposal, saved)
        vm.editRecipient(" $uri ")
        val origin = PaymentReviewOrigin("send", mockk()) { true }
        val recipient = vm.recipientAddressState.value
        val revision = vm.formRevision
        fun tap() = vm.reviewLink(
            recipient, origin, revision, { error("Failed") }, parser, { error("Unexpected memo") }
        ) { error("Invalid") }
        assertEquals("", saved.get<String>("send_recipient"))
        coVerify(exactly = 0) { proposal.open(any(), any()) }
        tap()
        vm.onAmountOrMemoEdited()
        tap()
        coVerify(exactly = 1) { proposal.open(PaymentDraft.Zip321(uri), any()) }
    }

    @Test
    fun returningToSendCanReviewAgainWhileAnOldParserIsStillExiting() = runTest {
        val uri = "zcash:example"
        val vm = vm(mockk())
        vm.editRecipient(uri)
        val first = co.electriccoin.zcash.ui.ScreenVisit()
        val resumed = co.electriccoin.zcash.ui.ScreenVisit()
        val exit = kotlinx.coroutines.CompletableDeferred<Unit>()
        var count = 0
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(uri) } coAnswers {
                val attempt = ++count
                try {
                    kotlinx.coroutines.awaitCancellation()
                } finally {
                    if (attempt == 1) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { exit.await() }
                }
            }
        }
        fun tap(visit: co.electriccoin.zcash.ui.ScreenVisit) = vm.reviewLink(
            vm.recipientAddressState.value, PaymentReviewOrigin("send", mockk(), visit::isCurrent),
            vm.formRevision, { error("Failure") }, parser, { error("Unexpected memo") }
        ) { error("Invalid") }
        tap(first)
        first.end()
        vm.cancelReview()
        kotlin.test.assertFalse(vm.preparingReview)
        tap(first)
        tap(resumed)
        exit.complete(Unit)
        runCurrent()
        assertEquals(2, count)
        kotlin.test.assertTrue(vm.preparingReview)
        vm.cancelReview()
        kotlin.test.assertFalse(vm.preparingReview)
    }

    @Test
    fun malformedOrStaleLinksDoNotOpenReviewOrSilentlyDropFields() = runTest {
        val proposal = mockk<CreateProposalUseCase>(relaxed = true)
        val vm = vm(proposal)
        var current = true
        val origin = PaymentReviewOrigin("send", mockk()) { current }
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(any()) } returns Zip321ParseUriValidation.SingleAddress("example")
        }
        var failures = 0
        fun enter(value: String) {
            vm.editRecipient(value)
            vm.reviewLink(
                vm.recipientAddressState.value, origin, vm.formRevision, {}, parser, { error("Unexpected memo") }
            ) { failures++ }
        }
        enter("zcash:example?memo=YWJj")
        enter("zcash:example invalid")
        enter("zcash:" + "a".repeat(4096))
        assertEquals(3, failures)
        current = false
        enter("zcash:example")
        coVerify(exactly = 1) { parser(any()) }
        coVerify(exactly = 0) { proposal.open(any(), any()) }
    }

    @Test
    fun amountlessLinkOpensAnEditableDraftWithoutProposingZero() = runTest {
        val proposal = mockk<CreateProposalUseCase>(relaxed = true)
        val vm = vm(proposal)
        val uri = "zcash:example?memo=YWJj"
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(uri) } returns Zip321ParseUriValidation.Valid(
                uri,
                mockk {
                    every { payments } returns listOf(mockk {
                        every { nonNegativeAmount } returns null
                        every { recipientAddress.value } returns "example"
                        every { memo?.data } returns "abc".encodeToByteArray()
                    })
                },
            )
        }
        val origin = PaymentReviewOrigin("send", mockk()) { true }
        vm.editRecipient(uri)
        var memo = ""
        vm.reviewLink(
            vm.recipientAddressState.value, origin, vm.formRevision, { error("Failure") }, parser, { memo = it.text }
        ) { error("Invalid") }
        assertEquals("abc", memo)
        coVerify(exactly = 0) { proposal.open(any(), any()) }
    }

    private fun amountState() = mockk<AmountState>(relaxed = true)

    private fun vm(createProposal: CreateProposalUseCase, saved: SavedStateHandle = SavedStateHandle()) =
        SendViewModel(
            exchangeRateRepository = mockk(relaxed = true),
            observeContactByAddress = mockk(relaxed = true),
            createProposal = createProposal,
            observeWalletAccounts = mockk(relaxed = true),
            navigateToSelectRecipient = mockk(relaxed = true),
            validateAddress = mockk(relaxed = true),
            savedStateHandle = saved,
        )
}
