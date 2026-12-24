package co.electriccoin.zcash.ui.screen.request.viewmodel

import androidx.lifecycle.ViewModelStore
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.usecase.Zip321BuildUriUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.request.model.OnAmount
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RequestFiatRecoveryTest {
    @Test
    fun rapidEditsBeforeRecompositionKeepEveryDigitAndMemoChangeButRejectOldConfirmation() = runTest {
        fixture(ReceiveAddressType.Unified) { vm, _, builder ->
            val first = amount(vm)
            first.onAmount(OnAmount.Number(2))
            first.onAmount(OnAmount.Number(5))
            assertEquals("25", amount(vm).request.amountState.amount)
            amount(vm).onDone()
            val memo = assertIs<RequestState.Memo>(vm.state.value)
            val zec = memo.request.memoState.zecAmount
            memo.onMemo(MemoState.Valid("a", 1, zec))
            memo.onMemo(MemoState.Valid("ab", 2, zec))
            memo.onDone()
            assertEquals("ab", assertIs<RequestState.Memo>(vm.state.value).request.memoState.text)
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
        }
    }

    @Test
    fun unavailableFiatRateBlocksShieldedRequest() = runTest {
        assertUnavailableRateBlocksRequest(ReceiveAddressType.Unified)
    }

    @Test
    fun unavailableFiatRateBlocksSaplingRequest() = runTest {
        assertUnavailableRateBlocksRequest(ReceiveAddressType.Sapling)
    }

    @Test
    fun unavailableFiatRateBlocksTransparentRequest() = runTest {
        assertUnavailableRateBlocksRequest(ReceiveAddressType.Transparent)
    }

    @Test
    fun switchingToFreshZecRequiresTheDisplayedUnavailableFiatDraft() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            val validRate = rates.value
            enterFiat(vm)
            rates.value = ExchangeRateState.OptedOut
            val unavailable = amount(vm)
            val oldAction = assertNotNull(unavailable.onStartZecAmount)
            assertEquals(FiatCurrency.USD, unavailable.request.amountState.fiatCurrency)
            assertEquals("25", unavailable.request.amountState.amount)
            rates.value = validRate
            oldAction()
            assertEquals("25", amount(vm).request.amountState.amount)
            assertNull(amount(vm).onStartZecAmount)

            rates.value = ExchangeRateState.OptedOut
            assertNotNull(amount(vm).onStartZecAmount).invoke()
            assertEquals(RequestCurrency.ZEC, amount(vm).request.amountState.currency)
            assertFalse(amount(vm).canContinue)
            amount(vm).onDone()
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
            amount(vm).onAmount(OnAmount.Number(2))
            amount(vm).onDone()
            assertIs<RequestState.QrCode>(vm.state.value)
            verify(exactly = 1) { builder.invoke(any(), match { it.compareTo(BigDecimal("2")) == 0 }, "") }
        }
    }

    @Test
    fun deletingTheFinalDigitPreservesTheOriginalFiatCurrency() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            val euro = FiatCurrency("EUR")
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, euro),
                expectedCurrency = euro,
                onRefresh = {},
            )
            amount(vm).onSwitch(RequestCurrency.FIAT)
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onAmount(OnAmount.Delete)
            assertEquals(euro, amount(vm).request.amountState.fiatCurrency)
            assertFalse(amount(vm).canContinue)
            amount(vm).onAmount(OnAmount.Number(2))
            amount(vm).onAmount(OnAmount.Number(5))
            assertTrue(amount(vm).canContinue)
            assertNull(amount(vm).onStartZecAmount)
            amount(vm).onDone()
            assertIs<RequestState.QrCode>(vm.state.value)
            verify(exactly = 1) { builder.invoke(any(), match { it.compareTo(BigDecimal("0.25")) == 0 }, "") }
        }
    }

    @Test
    fun aFiatDraftCannotRoundDownToAZeroZecRequest() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 50_000.0, FiatCurrency.USD),
                onRefresh = {},
            )
            amount(vm).onSwitch(RequestCurrency.FIAT)
            amount(vm).onAmount(OnAmount.Number(2))
            assertFalse(amount(vm).canContinue)
            amount(vm).onDone()
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
            amount(vm).onAmount(OnAmount.Number(5))
            assertTrue(amount(vm).canContinue)
            amount(vm).onDone()
            verify(exactly = 1) { builder.invoke(any(), match { it.compareTo(BigDecimal("0.0005")) == 0 }, "") }
        }
    }

    @Test
    fun changedCurrencyAndStaleRatesCannotCreateARequest() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            enterFiat(vm)
            val original = assertIs<ExchangeRateState.Data>(rates.value)
            val priorAction = amount(vm).onDone
            listOf(original.copy(expectedCurrency = FiatCurrency("EUR")), original.copy(isStale = true)).forEach {
                rates.value = it
                assertFalse(amount(vm).canContinue)
                priorAction()
                amount(vm).onDone()
                assertIs<RequestState.Amount>(vm.state.value)
            }
            rates.value = original
            assertTrue(amount(vm).canContinue)
            amount(vm).onDone()
            assertIs<RequestState.QrCode>(vm.state.value)
            verify(exactly = 1) { builder.invoke(any(), match { it.compareTo(BigDecimal("0.25")) == 0 }, "") }
        }
    }

    private fun TestScope.assertUnavailableRateBlocksRequest(type: ReceiveAddressType) {
        fixture(type) { vm, rates, builder ->
            enterFiat(vm)
            val oldNext = amount(vm).onDone
            assertTrue(amount(vm).canContinue)
            rates.value = ExchangeRateState.Data(onRefresh = {})
            assertFalse(amount(vm).canContinue)
            oldNext()
            amount(vm).onDone()
            val result = assertIs<RequestState.Amount>(vm.state.value, type.name)
            assertEquals(RequestCurrency.FIAT, result.request.amountState.currency)
            assertEquals("25", result.request.amountState.amount)
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
        }
    }

    @Test
    fun changingRecipientClearsInvoiceAndRetiredMemoActions() = runTest {
        val account = EditAccountFixtures.zodl()
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(account))
        fixture(ReceiveAddressType.Unified, selected) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onDone()
            val memo = assertIs<RequestState.Memo>(vm.state.value)
            memo.onDone()
            assertIs<RequestState.QrCode>(vm.state.value)
            selected.value = listOf(account.copy(unifiedAddress = "different"))
            memo.onDone()
            assertEquals("", amount(vm).request.qrCodeState.requestUri)
            selected.value = null
            assertIs<RequestState.Loading>(vm.state.value)
            verify(exactly = 1) { builder.invoke(any(), any(), any()) }
        }
    }

    private fun enterFiat(vm: RequestVM) {
        amount(vm).onSwitch(RequestCurrency.FIAT)
        amount(vm).onAmount(OnAmount.Number(2))
        amount(vm).onAmount(OnAmount.Number(5))
    }

    private fun amount(vm: RequestVM) = assertIs<RequestState.Amount>(vm.state.value)

    private fun TestScope.fixture(
        type: ReceiveAddressType,
        selection: MutableStateFlow<List<WalletAccount>?> = MutableStateFlow(listOf(EditAccountFixtures.zodl())),
        block: (RequestVM, MutableStateFlow<ExchangeRateState>, Zip321BuildUriUseCase) -> Unit,
    ) {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val store = ViewModelStore()
        val rate = ExchangeRateState.Data(
            isLoading = false,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
            onRefresh = {},
        )
        val rates = MutableStateFlow<ExchangeRateState>(rate)
        val builder = mockk<Zip321BuildUriUseCase> {
            every { this@mockk.invoke(any<String>(), any<BigDecimal>(), any<String>()) } returns "synthetic-request-uri"
        }
        val vm = RequestVM(
            addressTypeOrdinal = type.ordinal,
            application = RuntimeEnvironment.getApplication(),
            exchangeRateRepository = mockk<ExchangeRateRepository> { every { state } returns rates },
            getZcashCurrency = mockk(relaxed = true),
            zip321BuildUriUseCase = builder,
            accounts = mockk<AccountDataSource> {
                every { allAccounts } returns selection
                every { selectionRevision } returns 1L
            },
            access = AppAccessSession().apply { unlock() },
            writes = WalletWriteAccess(),
            navigationRouter = mockk(relaxed = true),
            shareQR = mockk(relaxed = true),
            observeAccountIcon = AccountIconFixtures.useCase(),
        )
        vm.visit.value = ScreenVisit()
        store.put("request", vm)
        val collection = backgroundScope.launch(dispatcher) { vm.state.collect {} }
        try {
            block(vm, rates, builder)
        } finally {
            collection.cancel()
            store.clear()
            Dispatchers.resetMain()
        }
    }
}
