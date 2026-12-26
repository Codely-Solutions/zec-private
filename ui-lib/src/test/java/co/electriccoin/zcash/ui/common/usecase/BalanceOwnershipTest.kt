package co.electriccoin.zcash.ui.common.usecase

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetArgs
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetVM
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownVM
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock

@OptIn(ExperimentalCoroutinesApi::class)
class BalanceOwnershipTest {
    @Test
    fun changingAccountsClearsOldTotalsAndPaymentViewsExcludePq() = runTest {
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
                every { allAccounts } returns MutableStateFlow(null)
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
                backgroundScope.launch(dispatcher) { pay.state.collect {} }
                backgroundScope.launch(dispatcher) { sheet.state.collect {} }
                assertEquals(Zatoshi(17), home.state.value.totalBalance)
                assertEquals(Zatoshi(10), pay.state.value.totalBalance)
                assertEquals(Zatoshi(7), sheet.state.value.pqTransparent?.amount)
                assertNull(sheet.state.value.total?.fiat)
                selected.value = account(next)
                assertNull(home.state.value.totalBalance)
                amounts.value = null
                assertNull(sheet.state.value.total)
                assertTrue(sheet.state.value.pools.isEmpty())
                assertNull(sheet.state.value.pqTransparent)
                amounts.value = pooled.copy(owner = next, pqTransparent = zero)
                assertEquals(Zatoshi(10), home.state.value.totalBalance)
                assertNull(sheet.state.value.pqTransparent)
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
