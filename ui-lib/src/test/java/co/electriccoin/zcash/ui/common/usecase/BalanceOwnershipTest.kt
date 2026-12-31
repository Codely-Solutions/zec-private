package co.electriccoin.zcash.ui.common.usecase

import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.design.util.stringRes
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetArgs
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetVM
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownVM
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

@OptIn(ExperimentalCoroutinesApi::class)
class BalanceOwnershipTest {
    @Test
    fun changingAccountsClearsOldTotalsAcrossHomeAndPayments() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            val owner = AccountUuid.new(ByteArray(16) { 1 })
            val next = AccountUuid.new(ByteArray(16) { 2 })
            fun account(id: AccountUuid) = mockk<WalletAccount> {
                every { sdkAccount } returns mockk { every { accountUuid } returns id }
                every { totalBalance } returns null
            }
            val selected = MutableStateFlow<WalletAccount?>(account(owner))
            val accounts = mockk<AccountDataSource> {
                every { selectedAccount } returns selected
            }
            val zero = Zatoshi(0)
            val pooled = BalancePools(owner, Zatoshi(7), Zatoshi(10), zero, zero, zero)
            val amounts = MutableStateFlow<BalancePools?>(pooled)
            val pools = mockk<GetBalancePoolsUseCase> { every { observe() } returns amounts }
            val stale = ExchangeRateState.Data(
                isStale = true,
                currencyConversion = FiatCurrencyConversion(Clock.System.now(), 100.0, FiatCurrency.USD),
                onRefresh = {}
            )
            val rates = mockk<ExchangeRateRepository> {
                every { state } returns MutableStateFlow<ExchangeRateState>(stale)
            }
            fun widget(home: Boolean) = BalanceWidgetVM(
                BalanceWidgetArgs(true, false, false, home), accounts, rates, pools, mockk()
            )
            val home = widget(true)
            val pay = widget(false)
            val sheet = BalanceBreakdownVM(pools, rates, mockk())
            try {
                backgroundScope.launch(dispatcher) { home.state.collect {} }
                val paymentJob = backgroundScope.launch(dispatcher) { pay.state.collect {} }
                val sheetJob = backgroundScope.launch(dispatcher) { sheet.state.collect {} }
                assertEquals(Zatoshi(17), home.state.value.totalBalance)
                assertEquals(Zatoshi(17), pay.state.value.totalBalance)
                assertEquals(Zatoshi(7), sheet.state.value.pqTransparent?.amount)
                assertNull(sheet.state.value.total?.fiat)
                assertNull(sheet.state.value.locked)
                amounts.value = pooled.copy(viewOnly = true, locked = Zatoshi(5))
                assertEquals(Zatoshi(5), sheet.state.value.locked)
                assertEquals(
                    stringRes(co.electriccoin.zcash.ui.R.string.balance_spending_unavailable),
                    sheet.state.value.subtitle
                )
                selected.value = account(next)
                assertNull(home.state.value.totalBalance)
                amounts.value = null
                assertNull(sheet.state.value.locked)
                assertNull(sheet.state.value.total)
                assertTrue(sheet.state.value.pools.isEmpty())
                assertNull(sheet.state.value.pqTransparent)
                amounts.value = pooled.copy(owner = next, pqTransparent = zero)
                assertEquals(Zatoshi(10), home.state.value.totalBalance)
                assertNull(sheet.state.value.pqTransparent)
                paymentJob.cancel()
                sheetJob.cancel()
                advanceTimeBy(ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds)
                runCurrent()
                selected.value = null
                amounts.value = null
                assertNull(pay.state.value.totalBalance)
                assertNull(sheet.state.value.locked)
                assertNull(sheet.state.value.total)
                assertTrue(sheet.state.value.pools.isEmpty())
                backgroundScope.launch(dispatcher) { pay.state.collect {} }
                backgroundScope.launch(dispatcher) { sheet.state.collect {} }
                selected.value = account(owner)
                amounts.value = pooled
                assertEquals(Zatoshi(17), pay.state.value.totalBalance)
                assertEquals(Zatoshi(17), sheet.state.value.total?.amount)
                selected.value = null
                assertNull(home.state.value.totalBalance)
            } finally {
                home.viewModelScope.cancel()
                pay.viewModelScope.cancel()
                sheet.viewModelScope.cancel()
            }
        } finally {
            Dispatchers.resetMain()
        }
    }
}
