package co.electriccoin.zcash.ui.screen.balances

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.android.sdk.model.WalletBalance
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.SHIELDING_THRESHOLD_ZATOSHI
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.ExchangeRateRepository
import co.electriccoin.zcash.ui.common.usecase.GetBalancePoolsUseCase
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS")
class PaymentBalanceWidgetTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun publicRemainderKeepsTheSpendableBreakdownAvailableUntilBalancesAreHidden() {
        val zero = Zatoshi(0)
        val empty = WalletBalance(zero, zero, zero)
        val router = mockk<NavigationRouter>(relaxed = true)
        fun widget(remainder: Long, orchard: WalletBalance = empty): BalanceWidgetState {
            val account = ZodlAccount(
                sdkAccount = Account.new(AccountUuid.new(ByteArray(16) { 1 })),
                unifiedAddress = "unified", transparentAddress = "public", saplingAddress = "legacy",
                orchardBalance = orchard, ironwoodBalance = empty, saplingBalance = empty,
                transparentBalance = Zatoshi(remainder), isSelected = true,
            )
            val accounts = mockk<AccountDataSource> {
                every { selectedAccount } returns MutableStateFlow<WalletAccount?>(account)
            }
            val rates = mockk<ExchangeRateRepository> {
                every { state } returns MutableStateFlow(ExchangeRateState.OptedOut)
            }
            val pools = mockk<GetBalancePoolsUseCase> { every { observe() } returns MutableStateFlow(null) }
            val vm = BalanceWidgetVM(BalanceWidgetArgs(true, true, false), accounts, rates, pools, router)
            try {
                vm.viewModelScope.launch { vm.state.collect {} }
                compose.waitForIdle()
                return vm.state.value
            } finally {
                vm.viewModelScope.cancel()
            }
        }

        assertNull(widget(0).button)
        assertEquals(zero, widget(0, WalletBalance(zero, zero, Zatoshi(500_000), zero)).button?.amount)
        assertEquals(zero, widget(1).button?.amount)
        val state = widget(SHIELDING_THRESHOLD_ZATOSHI)
        assertEquals(Zatoshi(SHIELDING_THRESHOLD_ZATOSHI), state.totalBalance)
        assertEquals(zero, state.button?.amount)
        val visible = mutableStateOf(true)
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(LocalBalancesAvailable provides visible.value) {
                    BalanceWidget(state)
                }
            }
        }
        compose.onNodeWithText("Spendable").assertIsDisplayed().performClick()
        verify(exactly = 1) { router.forward(SpendableBalanceArgs) }
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("Spendable").assertDoesNotExist()
    }
}
