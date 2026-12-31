package co.electriccoin.zcash.ui.screen.request.viewmodel

import androidx.lifecycle.ViewModelStore
import androidx.navigation.NavBackStackEntry
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.AccountIconFixtures
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.common.usecase.ShareQRUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321BuildUriUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.OnAmount
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RequestFiatRecoveryTest {
    @Test
    fun fiatRoundingNoticeUsesTheInvoiceAmountAndClearsAtAnExactRate() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            fun rate(price: Double) = FiatCurrencyConversion(Clock.System.now(), price, FiatCurrency.USD)
            val conversion = rate(300.0)
            rates.value = ExchangeRateState.Data(isLoading = false, currencyConversion = conversion, onRefresh = {})
            amount(vm).onSwitch(RequestCurrency.FIAT)
            amount(vm).onAmount(OnAmount.Number(1))
            val draft = amount(vm).request.amountState
            assertEquals(BigDecimal("0.99"), draft.roundedFiatEstimate(conversion))
            assertNull(draft.roundedFiatEstimate(rate(100.0)))
            assertNull(draft.roundedFiatEstimate(null))
            assertNull(draft.roundedFiatEstimate(rate(50000.0)))
            assertEquals(BigDecimal("0.00"), draft.copy(amount = "0.006").roundedFiatEstimate(rate(70.0)))
            assertNull(draft.copy(amount = "0.001").roundedFiatEstimate(rate(70.0)))
            amount(vm).onDone()
            verify(exactly = 1) {
                builder.invoke(any(), match { it.compareTo(BigDecimal("0.0033")) == 0 }, "")
            }
        }
    }

    @Test
    fun switchingToZecUsesTheSameAmountAsTheFiatRequestPreview() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 3.0, FiatCurrency.USD),
                onRefresh = {},
            )
            amount(vm).onSwitch(RequestCurrency.FIAT)
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onSwitch(RequestCurrency.ZEC)
            assertEquals("0.3333", amount(vm).request.amountState.amount)
            amount(vm).onDone()
            verify(exactly = 1) {
                builder.invoke(any(), match { it.compareTo(BigDecimal("0.3333")) == 0 }, "")
            }
        }
    }

    @Test
    fun onlyTheCurrentQrSharesItsDisplayedUriAfterReentry() = runTest {
        val share = mockk<ShareQRUseCase>(relaxed = true)
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        fixture(ReceiveAddressType.Unified, share = share, copy = copy) { vm, _, _ ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onDone()
            assertIs<RequestState.Memo>(vm.state.value).onDone()
            val old = assertIs<RequestState.QrCode>(vm.state.value)
            old.onBack()
            assertIs<RequestState.Memo>(vm.state.value).onDone()
            val app = org.robolectric.Shadows.shadowOf(RuntimeEnvironment.getApplication())
            old.onSharePaymentLink()
            kotlin.test.assertNull(app.nextStartedActivity)
            old.onQrCodeShare()
            old.onCopyPaymentLink()
            verify(exactly = 0) { copy(any()) }
            coVerify(exactly = 0) { share(any(), any(), any(), any(), any(), any()) }
            val current = assertIs<RequestState.QrCode>(vm.state.value)
            current.onSharePaymentLink()
            val chooser = app.nextStartedActivity
            assertEquals(android.content.Intent.ACTION_CHOOSER, chooser.action)
            val send = requireNotNull(chooser.getParcelableExtra(
                android.content.Intent.EXTRA_INTENT, android.content.Intent::class.java
            ))
            assertEquals(current.toQrState().qrData, send.getStringExtra(android.content.Intent.EXTRA_TEXT))
            verify(exactly = 0) { copy(any()) }
            current.onQrCodeShare()
            current.onCopyPaymentLink()
            vm.visit.value = null
            current.onSharePaymentLink()
            kotlin.test.assertNull(app.nextStartedActivity)
            current.onCopyPaymentLink()
            verify(exactly = 1) { copy(current.toQrState().qrData) }
            coVerify(exactly = 1) { share(current.toQrState().qrData, any(), any(), any(), any(), any()) }
        }
    }

    @Test
    fun halfCentConversionUsesTheDecimalRateDisplayedToTheUser() = runTest {
        fixture(ReceiveAddressType.Unified) { vm, rates, _ ->
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 1.015, FiatCurrency.USD),
                onRefresh = {},
            )
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onSwitch(RequestCurrency.FIAT)
            assertEquals("1.02", amount(vm).request.amountState.amount)
        }
    }

    @Test
    fun requestsCannotSilentlyDropAnExcessDigit() = runTest {
        for (input in listOf("21000001", "1.000000009", "0.000000001", "1234567890123456789")) {
            fixture(ReceiveAddressType.Transparent) { vm, _, builder ->
                val start = amount(vm)
                input.forEach {
                    start.onAmount(if (it == '.') OnAmount.Separator(".") else OnAmount.Number(it.digitToInt()))
                }
                val invalid = amount(vm)
                assertEquals(input, invalid.request.amountState.amount)
                assertFalse(invalid.canContinue)
                invalid.onDone()
                invalid.onSwitch(RequestCurrency.FIAT)
                assertEquals(input, amount(vm).request.amountState.amount)
                verify(exactly = 0) { builder.invoke(any(), any(), any()) }

                invalid.onAmount(OnAmount.Delete)
                val corrected = amount(vm)
                assertEquals(input.dropLast(1), corrected.request.amountState.amount)
                assertEquals(input in listOf("21000001", "1.000000009"), corrected.canContinue)
            }
        }
    }

    @Test
    fun aHigherRateCannotEnableAShortenedFiatRequest() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            amount(vm).onSwitch(RequestCurrency.FIAT)
            val keypad = amount(vm)
            val entered = "21000000019"
            entered.forEach { keypad.onAmount(OnAmount.Number(it.digitToInt())) }
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 101.0, FiatCurrency.USD),
                onRefresh = {},
            )
            assertEquals(entered, amount(vm).request.amountState.amount)
            assertFalse(amount(vm).canContinue)
            amount(vm).onDone()
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
            amount(vm).onAmount(OnAmount.Delete)
            assertTrue(amount(vm).canContinue)
        }
    }

    @Test
    fun fiatRequestsRecheckTheMaximumWhenTheRateChanges() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            amount(vm).onSwitch(RequestCurrency.FIAT)
            "2100000000".forEach { amount(vm).onAmount(OnAmount.Number(it.digitToInt())) }
            val atLimit = amount(vm)
            assertTrue(atLimit.canContinue)
            rates.value = ExchangeRateState.Data(
                isLoading = false,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 99.0, FiatCurrency.USD),
                onRefresh = {},
            )
            assertFalse(amount(vm).canContinue)
            atLimit.onDone()
            amount(vm).onDone()
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
            amount(vm).onAmount(OnAmount.Delete)
            assertTrue(amount(vm).canContinue)
        }
    }

    @Test
    fun anUnavailableRateDoesNotTrapALargeFiatDraft() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, rates, builder ->
            val draft = amount(vm)
            repeat(2) { draft.onAmount(OnAmount.Number(2)) }
            repeat(4) { draft.onAmount(OnAmount.Number(0)) }
            amount(vm).onSwitch(RequestCurrency.FIAT)
            assertEquals("22000000.00", amount(vm).request.amountState.amount)
            rates.value = ExchangeRateState.OptedOut
            amount(vm).onAmount(OnAmount.Delete)
            assertEquals("22000000.0", amount(vm).request.amountState.amount)
            assertFalse(amount(vm).canContinue)
            amount(vm).onDone()
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
        }
    }

    @Test
    fun editingConvertedThousandsKeepsDisplayedDigitsAndInvoiceInAgreement() = runTest {
        fixture(ReceiveAddressType.Transparent) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onAmount(OnAmount.Number(0))
            amount(vm).onSwitch(RequestCurrency.FIAT)
            assertEquals("1000.00", amount(vm).request.amountState.amount)
            repeat(4) { amount(vm).onAmount(OnAmount.Delete) }
            assertEquals("100", amount(vm).request.amountState.amount)
            amount(vm).onDone()
            verify(exactly = 1) { builder.invoke(any(), match { it.compareTo(BigDecimal.ONE) == 0 }, "") }
        }
    }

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
    fun editingAmountRetainsMemoButRevokesThePreviousSteps() = runTest {
        fixture(ReceiveAddressType.Unified) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onDone()
            fun memo() = assertIs<RequestState.Memo>(vm.state.value)
            memo().onMemo(MemoState.new("Lunch", "1"))
            val old = memo()
            old.onBack()
            amount(vm).onDone()
            old.onMemo(MemoState.new("stale", "1"))
            old.onDone()
            assertEquals("Lunch", memo().request.memoState.text)
            memo().onBack()
            amount(vm).onAmount(OnAmount.Number(2))
            amount(vm).onDone()
            assertEquals(MemoState.new("Lunch", "12"), memo().request.memoState)
            memo().onDone()
            verify(exactly = 1) { builder.invoke(any(), BigDecimal("12"), "Lunch") }
        }
    }

    @Test
    fun oversizedMemoRemainsEditableAfterAmountCorrection() = runTest {
        fixture(ReceiveAddressType.Sapling) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onDone()
            fun memo() = assertIs<RequestState.Memo>(vm.state.value)
            val text = "é".repeat(257)
            memo().onMemo(MemoState.new(text, "1"))
            memo().onBack()
            amount(vm).onAmount(OnAmount.Number(2))
            amount(vm).onDone()
            memo().onDone()
            assertEquals(text, memo().request.memoState.text)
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
    fun viewOnlyRequestIdentifiesTheRecipientBeforeSharing() = runTest {
        val account = EditAccountFixtures.viewOnly("Savings").copy(isSelected = true, unifiedAddress = "synthetic")
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(account))
        val copy = mockk<CopyToClipboardUseCase>(relaxed = true)
        fixture(ReceiveAddressType.Unified, selected, copy = copy) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            amount(vm).onDone()
            assertIs<RequestState.Memo>(vm.state.value).onDone()
            val qr = assertIs<RequestState.QrCode>(vm.state.value)
            kotlin.test.assertTrue(qr.receiverNotice != null)
            assertEquals(account.name, qr.accountName)
            assertEquals("synthetic", qr.walletAddress.address)
            assertEquals("zcash:synthetic?amount=1&memo=YWJj", qr.toQrState().qrData)
            selected.value = listOf(account.copy(transparentBalance = cash.z.ecc.android.sdk.model.Zatoshi(42)))
            assertEquals(qr.accountName, assertIs<RequestState.QrCode>(vm.state.value).accountName)
            selected.value = listOf(account.copy(name = stringRes("Travel")))
            val renamed = assertIs<RequestState.QrCode>(vm.state.value)
            assertEquals(stringRes("Travel"), renamed.accountName)
            renamed.onCopyPaymentLink()
            selected.value = listOf(EditAccountFixtures.viewOnly("Other").copy(
                isSelected = true, sdkAccount = EditAccountFixtures.sdkAccount(4), unifiedAddress = "other",
            ))
            assertEquals("", amount(vm).request.qrCodeState.requestUri)
            renamed.onCopyPaymentLink()
            verify(exactly = 1) { copy(qr.toQrState().qrData) }
            verify(exactly = 1) { builder.invoke("synthetic", any(), any()) }
        }
    }

    @Test
    fun balanceRefreshKeepsKeypadInputButReturningToTheSameAddressRetiresOldTaps() = runTest {
        val account = EditAccountFixtures.zodl()
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(account))
        fixture(ReceiveAddressType.Unified, selected) { vm, _, _ ->
            val keypad = amount(vm).onAmount
            keypad(OnAmount.Number(1))
            selected.value = listOf(account.copy(transparentBalance = cash.z.ecc.android.sdk.model.Zatoshi(42)))
            keypad(OnAmount.Number(2))
            assertEquals("12", amount(vm).request.amountState.amount)
            selected.value = null
            selected.value = listOf(account)
            keypad(OnAmount.Number(3))
            assertFalse(amount(vm).canContinue)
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
            kotlin.test.assertFalse(assertIs<RequestState.QrCode>(vm.state.value).receiverNotice != null)
            selected.value = listOf(account.copy(unifiedAddress = "different"))
            memo.onDone()
            assertEquals("", amount(vm).request.qrCodeState.requestUri)
            selected.value = null
            assertIs<RequestState.Loading>(vm.state.value)
            verify(exactly = 1) { builder.invoke(any(), any(), any()) }
        }
    }

    @Test
    fun missingReceiverClearsTheAmountAndRecoversWhenAvailable() = runTest {
        val selected = MutableStateFlow<List<WalletAccount>?>(listOf(EditAccountFixtures.zodl()))
        fixture(ReceiveAddressType.Transparent, selected) { vm, _, builder ->
            amount(vm).onAmount(OnAmount.Number(1))
            val previous = amount(vm)
            selected.value = listOf(EditAccountFixtures.viewOnly().copy(isSelected = true, transparentAddress = null))
            assertIs<RequestState.Unavailable>(vm.state.value)
            previous.onDone()
            selected.value = listOf(EditAccountFixtures.zodl())
            assertFalse(amount(vm).canContinue)
            verify(exactly = 0) { builder.invoke(any(), any(), any()) }
        }
    }

    @Test
    fun unknownRestoredReceiverCannotStartARequest() = runTest {
        fixture(ReceiveAddressType.Unified, ordinal = -1) { vm, _, _ ->
            assertIs<RequestState.Unavailable>(vm.state.value)
        }
    }

    @Test
    fun unavailableBackCannotPopTheNextVisitAfterKeyboardDismissal() = runTest {
        val pending = io.mockk.slot<(NavBackStackEntry?) -> NavigationCommand?>()
        val router = mockk<NavigationRouter> { every { custom(capture(pending)) } returns Unit }
        val entry = mockk<NavBackStackEntry> { every { id } returns "request" }
        fixture(ReceiveAddressType.Transparent, ordinal = -1, router = router) { vm, _, _ ->
            assertIs<RequestState.Unavailable>(vm.state.value)
            vm.onBack()
            val command = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
            vm.visit.value?.end()
            vm.visit.value = ScreenVisit()
            assertNull(command.resolve(entry))
            vm.onBack()
            val current = assertIs<NavigationCommand.FromEntry>(pending.captured(entry))
            assertEquals(NavigationCommand.Back, current.resolve(entry))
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
        share: ShareQRUseCase = mockk(relaxed = true),
        copy: CopyToClipboardUseCase = mockk(relaxed = true),
        ordinal: Int = type.ordinal,
        router: NavigationRouter = mockk(relaxed = true),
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
            every { this@mockk.invoke(any<String>(), any<BigDecimal>(), any<String>()) } returns
                "zcash:synthetic?amount=1&memo=YWJj"
        }
        val vm = RequestVM(
            viewOnlyContent = mockk<ViewOnlyContent> { every { receiveNotice } returns stringRes("View only") },
            addressTypeOrdinal = ordinal,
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
            navigationRouter = router,
            entryId = "request",
            shareQR = share,
            copyToClipboard = copy,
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
