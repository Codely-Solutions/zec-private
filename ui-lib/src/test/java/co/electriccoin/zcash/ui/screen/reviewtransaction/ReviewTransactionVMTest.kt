package co.electriccoin.zcash.ui.screen.reviewtransaction

import androidx.compose.ui.graphics.Color
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.usecase.PreparePaymentReviewUseCase
import io.mockk.slot
import io.mockk.verify
import kotlin.test.assertIs
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.Proposal
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import kotlin.time.Clock
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.metadata.MetadataV3
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ObserveContactByAddressUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveProposalUseCase
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.ReviewedPaymentStore
import co.electriccoin.zcash.ui.design.R
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.imageRes
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/**
 * The sending account's row shows the account's icon as the rest of the app does: the Zodl mark on
 * the account's colour once it has one, its own drawable before.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReviewTransactionVMTest {
    private val rates = MutableStateFlow<ExchangeRateState>(ExchangeRateState.OptedOut)
    private val zodl = EditAccountFixtures.zodl()
    private val access = AppAccessSession().apply { unlock() }
    private val reviews = ReviewedPaymentStore(mockk(), access, WalletWriteAccess())
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val preparation = mockk<PreparePaymentReviewUseCase>(relaxed = true)

    private val accounts = MutableStateFlow<List<WalletAccount>?>(listOf(zodl, EditAccountFixtures.viewOnly()))

    @BeforeTest
    fun setUp() {
        Dispatchers.setMain(StandardTestDispatcher())
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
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

    private suspend fun vm(metadata: Map<AccountUuid, MetadataV3>): ReviewTransactionVM {
        val proposal = proposal()
        val prepared = reviews.bind(proposal, PaymentDraftOwner(zodl, "send", checkNotNull(access.capture())) { true })
        return ReviewTransactionVM(
            getWalletAccounts = EditAccountFixtures.getWalletAccounts(accounts),
            observeContactByAddress =
                mockk<ObserveContactByAddressUseCase> { every { this@mockk(any()) } returns flowOf(null) },
            observeProposal =
                mockk<ObserveProposalUseCase> { every { observeNullable() } returns flowOf(proposal) },
            observeAccountIcon = AccountIconFixtures.useCase(MutableStateFlow(metadata)),
            rates = mockk { every { state } returns rates },
            navigationRouter = router,
            submitProposal = mockk(relaxed = true),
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
