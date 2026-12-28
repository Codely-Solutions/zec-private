package co.electriccoin.zcash.ui.screen.home

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringMessageState
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsMessageState
import co.electriccoin.zcash.ui.screen.home.syncing.WalletSyncingMessageState
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class HomeMessagePrivacyTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun hidingDuringExitDiscardsShieldContentAndActions() {
        var clicks = 0
        val visible = mutableStateOf(false)
        val banner = ShieldFundsMessageState(stringRes("Public funds"), { clicks++ }, { clicks++ })
        val message = mutableStateOf<HomeMessageState?>(banner)
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(LocalBalancesAvailable provides visible.value) {
                    HomeMessage(message.value)
                }
            }
        }
        assertShieldAbsent()
        visible.value = true
        compose.onNodeWithText("Unshielded Balance").performClick()
        compose.onNodeWithText("Shield").performClick()
        assertEquals(2, clicks)
        compose.mainClock.autoAdvance = false
        message.value = null
        compose.mainClock.advanceTimeBy(100)
        compose.onNodeWithText("Shield").assertExists()
        visible.value = false
        compose.mainClock.advanceTimeByFrame()
        assertShieldAbsent()
        visible.value = true
        compose.mainClock.advanceTimeByFrame()
        assertShieldAbsent()
    }

    @Test
    fun restoringKeepsProgressWithoutRevealingSpendability() {
        val visible = mutableStateOf(true)
        val restoring = mutableStateOf(WalletRestoringMessageState(true, 50f) {})
        compose.setContent {
            ZcashTheme {
                CompositionLocalProvider(LocalBalancesAvailable provides visible.value) {
                    HomeMessage(restoring.value)
                }
            }
        }
        compose.onNodeWithText("Funds available", substring = true).assertIsDisplayed()
        restoring.value = WalletRestoringMessageState(true, 100f) {}
        compose.onNodeWithText("Restoring Your Wallet", substring = true).assertIsDisplayed()
        compose.onNodeWithText("100.0%", substring = true).assertDoesNotExist()
        visible.value = false
        compose.onNodeWithText("Funds available", substring = true, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Keep ZEC Private open", substring = true).assertIsDisplayed()
    }

    @Test
    fun hiddenShieldOfferDoesNotSuppressOtherwiseEligibleNotices() {
        val home = HomeState.preview.copy(message = ShieldFundsMessageState(stringRes("Funds"), null) {})
        assertEquals(false, home.blocksNotices(balancesVisible = false))
        assertEquals(true, home.blocksNotices(balancesVisible = true))
        assertEquals(true, home.copy(isSyncComplete = false).blocksNotices(balancesVisible = false))
        assertEquals(true, HomeState.preview.blocksNotices(balancesVisible = false))
    }

    @Test
    fun activeScanCannotAnnounceCompletionEvenWhenTheEstimateRoundsUp() {
        val message = mutableStateOf<HomeMessageState>(WalletSyncingMessageState(99.94f) {})
        compose.setContent { ZcashTheme { HomeMessage(message.value) } }
        compose.onNodeWithText("99.9%", substring = true).assertIsDisplayed()
        message.value = WalletSyncingMessageState(99.96f) {}
        compose.onNodeWithText("Syncing wallet").assertIsDisplayed()
        compose.onNodeWithText("100.0%", substring = true).assertDoesNotExist()
        for (estimate in listOf(99.95f, 101f, Float.NaN, -1f)) {
            assertEquals(null, estimate.activeScanPercent())
        }
    }

    private fun assertShieldAbsent() {
        for (text in listOf("Unshielded Balance", "Public funds", "Shield")) {
            compose.onNodeWithText(text, useUnmergedTree = true).assertDoesNotExist()
        }
    }
}
