package co.electriccoin.zcash.ui.screen.balances.breakdown

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.exchangerate.widget.createExchangeRateText
import kotlin.time.Clock
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PqBalanceRenderTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hidingBalancesAlsoHidesPoolPresenceAndWarning() {
        val visible = mutableStateOf(true)
        val item = BalanceBreakdownItemState(stringRes(R.string.balance_breakdown_pool_pq), Zatoshi(123), null)
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                CompositionLocalProvider(LocalBalancesAvailable provides visible.value) {
                    Column {
                        LockedBalance(Zatoshi(123))
                        PqBalance(item)
                    }
                }
            }
        }
        compose.onNodeWithText("Post-quantum transparent").assertIsDisplayed()
        compose.onNodeWithText("This balance is public", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Of this total", substring = true).assertIsDisplayed()
        compose.runOnIdle { visible.value = false }
        compose.onNodeWithText("Of this total", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Post-quantum transparent").assertDoesNotExist()
        compose.onNodeWithText("This balance is public", substring = true).assertDoesNotExist()
    }

    @Test
    fun fiatDisplayRejectsStaleAndMismatchedRatesWhileRefreshing() {
        val usd = ExchangeRateState.Data(
            isLoading = true,
            currencyConversion = FiatCurrencyConversion(Clock.System.now(), 123.0, FiatCurrency.USD),
            onRefresh = {}
        )
        val eur = usd.copy(expectedCurrency = FiatCurrency("EUR"))
        val labels = mutableListOf<String>()
        compose.setContent {
            val values = listOf(usd, usd.copy(isStale = true), eur)
            val formatted = values.map { createExchangeRateText(it, stringRes("hidden"), Zatoshi(100_000_000), false) }
            androidx.compose.runtime.SideEffect {
                labels.clear()
                labels.addAll(formatted)
            }
        }
        compose.runOnIdle {
            assertTrue(labels.first().contains("123"))
            assertEquals(usd.expectedCurrency.symbol, labels[1])
            assertEquals(eur.expectedCurrency.symbol, labels[2])
        }
    }
}
