package co.electriccoin.zcash.ui.screen.transactionhistory

import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.withStyle
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
class ActivityWarningLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun pausingOrRemovingAnActivityRowStopsItsRefreshUntilResumed() {
        val owner = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val show = mutableStateOf(true)
        var active = 0
        val row = ActivityStateFixture.new().copy(
            refreshDeposit = "deposit",
            onDisplayed = {
                active++
                try {
                    awaitCancellation()
                } finally {
                    active--
                }
            },
        )
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    if (show.value) Activity(row)
                }
            }
        }
        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.runOnIdle {
            assertEquals(1, active)
            owner.lifecycle.currentState = Lifecycle.State.STARTED
        }
        compose.runOnIdle {
            assertEquals(0, active)
            owner.lifecycle.currentState = Lifecycle.State.RESUMED
        }
        compose.runOnIdle {
            assertEquals(1, active)
            show.value = false
        }
        compose.runOnIdle { assertEquals(0, active) }
    }

    @Test
    fun aLongAmountLeavesTheStatusVisibleAndTappable() {
        val title = "Incomplete deposit"
        val value = "12,345,678.12345678 USDC"
        val visible = mutableStateOf(true)
        var opened = 0
        val row = ActivityStateFixture.new().copy(
            title = stringRes(title), value = stringRes(value).withStyle(), onClick = { opened++ }
        )
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(
                    LocalDensity provides Density(LocalDensity.current.density, 1.5f),
                    LocalBalancesAvailable provides visible.value,
                ) { Activity(row, Modifier.width(288.dp)) }
            }
        }
        compose.onNodeWithContentDescription("Shielded outputs", useUnmergedTree = true).assertIsDisplayed()
        val status = compose.onNodeWithText(title, useUnmergedTree = true).assertIsDisplayed()
        val amount = compose.onNodeWithText(value, useUnmergedTree = true).assertIsDisplayed()
        val amountBounds = amount.fetchSemanticsNode().boundsInRoot
        val titleBounds = status.fetchSemanticsNode().boundsInRoot
        assertTrue(amountBounds.top >= titleBounds.bottom, "Amount $amountBounds should follow title $titleBounds")
        compose.onNodeWithText(title).performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            visible.value = false
        }
        status.assertIsDisplayed()
        amount.assertDoesNotExist()
    }
}
