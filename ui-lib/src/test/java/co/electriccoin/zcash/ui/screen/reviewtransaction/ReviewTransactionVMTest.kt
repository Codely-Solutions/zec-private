package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import co.electriccoin.zcash.ui.common.model.AccountMembership
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/**
 * The sending account's row shows the account's icon as the rest of the app does: the Zodl mark on
 * the account's colour once it has one, its own drawable before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewTransactionVMTest {
    private val contacts = MutableSharedFlow<List<EnhancedABContact>?>(replay = 1)
    private val rates = MutableStateFlow<ExchangeRateState>(ExchangeRateState.OptedOut)
    private val zodl = EditAccountFixtures.zodl()
    private val access = AppAccessSession().apply { unlock() }
    private val checks = MutableSharedFlow<Unit>(replay = 1).apply { tryEmit(Unit) }
    private val reviews = ReviewedPaymentStore(
        mockk { every { selectionChecks } returns checks },
        access,
        WalletWriteAccess(),
    )
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val submit = mockk<co.electriccoin.zcash.ui.common.usecase.SubmitProposalUseCase>(relaxed = true)
    private val preparation = mockk<PreparePaymentReviewUseCase>(relaxed = true)

    private val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(zodl, EditAccountFixtures.viewOnly()))

    private val roster = MutableStateFlow<AccountMembership?>(
        AccountMembership(accounts.value.orEmpty().map { it.sdkAccount.accountUuid }, true, true)
    )

    @Test
    fun senderVisibilityUsesRegisteredAccountsEvenBeforeTheirAddressesLoad() = runTest {
        accounts.value = listOf(zodl)
        val vm = vm(emptyMap())
        collect(vm)
        sender(vm)
        roster.value = null
        runCurrent()
        sender(vm)
        roster.value = AccountMembership(listOf(zodl.sdkAccount.accountUuid), true, true)
        runCurrent()
        assertEquals(0, assertNotNull(vm.state.value).items.filterIsInstance<SenderState>().size)
    }

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun orchardWarningAndSendAreBoundToTheDisplayedVisit() = runTest {
        val request = proposal()
        every { request.proposal.usesOrchardInputs() } returns true
        val vm = vm(emptyMap(), request)
        val first = ScreenVisit()
        vm.onVisit(first)
        collect(vm)
        val initial = assertNotNull(vm.state.value)
        val expired = assertNotNull(initial.orchardWarningSheet)
        initial.primaryButton.onClick()
        runCurrent()
        coVerify(exactly = 0) { submit.submitReviewed(any(), any(), any(), any()) }

        first.end()
        val next = ScreenVisit()
        vm.onVisit(next)
        runCurrent()
        expired.primaryAction.onClick()
        assertNotNull(expired.secondaryAction).onClick()
        runCurrent()
        verify(exactly = 0) { router.custom(any()) }
        val warning = assertNotNull(vm.state.value?.orchardWarningSheet)
        warning.primaryAction.onClick()
        runCurrent()
        warning.onBack()
        verify(exactly = 0) { router.custom(any()) }
        val approved = assertNotNull(vm.state.value)
        assertNull(approved.orchardWarningSheet)
        approved.primaryButton.onClick()
        runCurrent()
        coVerify(exactly = 1) { submit.submitReviewed(any(), "review", next, any()) }
    }

    @Test
    fun paymentReviewDoesNotWaitForContactsOrSaveFromAnExpiredVisit() = runTest {
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(pending)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        val request = proposal().let { Zip321TransactionProposal(it.destination, it.amount, it.memo, it.proposal) }
        val vm = vm(emptyMap(), request)
        val visit = ScreenVisit()
        vm.onVisit(visit)
        collect(vm)
        fun receiver() = assertNotNull(vm.state.value).items.filterIsInstance<ReceiverExpandedState>().single()
        assertNull(receiver().name)
        assertNull(receiver().saveButton)
        contacts.emit(emptyList())
        runCurrent()
        val save = assertNotNull(receiver().saveButton)
        save.onClick()
        val delayed = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        contacts.emit(null)
        runCurrent()
        assertNull(receiver().saveButton)
        assertNull(delayed.resolve(entry))
        contacts.emit(emptyList())
        runCurrent()
        assertNotNull(receiver().saveButton).onClick()
        val locked = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        access.lock()
        assertNull(locked.resolve(entry))
        visit.end()
        save.onClick()
        verify(exactly = 2) { router.custom(any()) }
    }

    @Test
    fun aColoredZodlAccountSendsWithItsMarkOnItsColor() =
        runTest {
            val vm = vm(metadata = mapOf(zodl.sdkAccount.accountUuid to AccountIconFixtures.metadata(Color(COLOR))))
            collect(vm)

            assertEquals(
                ImageResource.Layered(
                    background = Color(COLOR),
                    foreground = ImageResource.ByDrawable(R.drawable.ic_item_zodl_glyph)
                ),
                sender(vm).icon
            )
        }

    @Test
    fun aZodlAccountWithoutAColorSendsWithItsOwnIcon() =
        runTest {
            val vm = vm(metadata = emptyMap())
            collect(vm)

            assertEquals(imageRes(zodl.icon), sender(vm).icon)
        }

    @Test
    fun anOpenReviewDropsExpiredOrMismatchedQuotesWithoutChangingZec() = runTest {
        val quote = ExchangeRateState.Data(
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        rates.value = quote
        val vm = vm(emptyMap())
        collect(vm)
        fun amount() = assertNotNull(vm.state.value).items.filterIsInstance<AmountState>().single()
        val total = amount().amount
        assertEquals(quote, amount().exchangeRate)
        for (invalid in listOf(quote.copy(isStale = true), quote.copy(expectedCurrency = FiatCurrency("EUR")))) {
            rates.value = invalid
            runCurrent()
            assertEquals(invalid.copy(currencyConversion = null), amount().exchangeRate)
            assertEquals(total, amount().amount)
        }
        rates.value = ExchangeRateState.OptedOut
        runCurrent()
        assertEquals(ExchangeRateState.OptedOut, amount().exchangeRate)
    }

    @Test
    fun engineReplacementRetiresReviewEvenWhenAccountAndProposalStayTheSame() = runTest {
        var originalEngine = true
        val vm = vm(emptyMap(), currentEngine = { originalEngine })
        collect(vm)
        sender(vm)
        originalEngine = false
        checks.emit(Unit)
        runCurrent()
        assertIs<MessageState>(assertNotNull(vm.state.value).items.single())
    }

    @Test
    fun expiredSoftwareReviewDiscardsOnlyItsOwnPaymentOnBack() = runTest {
        val pending = slot<(NavBackStackEntry?) -> NavigationCommand?>()
        every { router.custom(capture(pending)) } returns Unit
        val entry = mockk<NavBackStackEntry> { every { id } returns "review" }
        val vm = vm(emptyMap())
        vm.onVisit(ScreenVisit())
        collect(vm)
        val original = assertNotNull(reviews.current.value)
        sender(vm)
        access.lock()
        access.unlock()
        runCurrent()
        val expired = assertNotNull(vm.state.value)
        assertIs<MessageState>(expired.items.single())
        expired.onBack()
        val back = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        assertEquals(NavigationCommand.Back, back.resolve(entry))
        verify(exactly = 1) { preparation.discard(original) }

        expired.onBack()
        val delayed = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
        reviews.bind(proposal(), PaymentDraftOwner(zodl, "send", checkNotNull(access.capture())) { true })
        assertEquals(NavigationCommand.Back, delayed.resolve(entry))
        verify(exactly = 1) { preparation.discard(any()) }
    }

    private fun sender(vm: ReviewTransactionVM) =
        assertNotNull(assertNotNull(vm.state.value).items.filterIsInstance<SenderState>().singleOrNull())

    private suspend fun vm(
        metadata: Map<AccountUuid, MetadataV3>,
        requested: SendTransactionProposal? = null,
        currentEngine: () -> Boolean = { true },
    ): ReviewTransactionVM {
        val proposal = requested ?: proposal()
        val grant = checkNotNull(access.capture())
        val owner = PaymentDraftOwner(zodl, "send", { grant() && currentEngine() }) { true }
        val prepared = reviews.bind(proposal, owner)
        return ReviewTransactionVM(
            getWalletAccounts = EditAccountFixtures.getWalletAccounts(accounts).also { wallets ->
                every { wallets.membership() } returns roster
            },
            observeContactByAddress =
                ObserveContactByAddressUseCase(mockk {
                    every { this@mockk.contacts } returns this@ReviewTransactionVMTest.contacts
                }),
            observeProposal =
                mockk<ObserveProposalUseCase> { every { observeNullable() } returns flowOf(proposal) },
            observeAccountIcon = AccountIconFixtures.useCase(MutableStateFlow(metadata)),
            rates = mockk { every { state } returns rates },
            navigationRouter = router,
            submitProposal = submit,
            reviews = reviews,
            preparation = preparation,
            args = ReviewTransactionArgs(prepared.id),
            entryId = "review",
        )
    }

    private suspend fun proposal(): SendTransactionProposal =
        RegularTransactionProposal(
            destination = WalletAddress.Unified.new(RECIPIENT),
            amount = Zatoshi(1234L),
            memo = Memo(""),
            proposal =
                mockk<Proposal> {
                    every { totalFeeRequired() } returns Zatoshi(1000L)
                    every { usesOrchardInputs() } returns false
                    every { toByteArray() } returns byteArrayOf()
                },
        )

    private fun TestScope.collect(vm: ReviewTransactionVM) {
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect { } }
        runCurrent()
    }

    private companion object {
        const val RECIPIENT = "recipient"
        const val COLOR = 0xFFBE38F3
    }
}
