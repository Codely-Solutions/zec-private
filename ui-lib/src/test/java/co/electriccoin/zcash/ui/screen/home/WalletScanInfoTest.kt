package co.electriccoin.zcash.ui.screen.home

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import cash.z.ecc.android.sdk.Synchronizer
import cash.z.ecc.android.sdk.model.PercentDecimal
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.model.WalletSnapshot
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import kotlin.test.assertEquals
import kotlinx.coroutines.CancellationException
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class WalletScanInfoTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun delayedConnectionHelpEndsAsSoonAsTheTipIsFresh() {
        val snapshot = mutableStateOf<WalletSnapshot?>(restoring.copy(isChainTipFresh = false))
        var opened = 0
        compose.setContent {
            ZcashTheme {
                WalletScanSheet(snapshot.value, onSettings = { opened++ }, connectionHelp = true) {}
            }
        }
        compose.onNodeWithText("Your balance may be out of date", substring = true).assertExists()
        compose.runOnIdle { snapshot.value = null }
        compose.onNodeWithText("Your balance may be out of date", substring = true).assertExists()
        compose.onNodeWithText("Wallet synced").assertDoesNotExist()
        compose.onNodeWithText("Advanced Settings").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, opened)
            snapshot.value = restoring
        }
        compose.onNodeWithText("Advanced Settings").assertDoesNotExist()
    }

    private val restoring = WalletSnapshot(
        isChainTipFresh = true,
        status = Synchronizer.Status.SYNCING,
        progress = PercentDecimal(1f),
        synchronizerError = null,
        isSpendable = false,
        restoringState = WalletRestoringState.RESTORING,
        blocksRemaining = 1,
    )

    @Test
    fun onlyCaughtUpScansWithoutAnActiveFaultReportCompletion() {
        val synced = restoring.copy(status = Synchronizer.Status.SYNCED, blocksRemaining = 0)
        val failure = SynchronizerError.Processor(IllegalStateException())
        val cancelled = SynchronizerError.Processor(CancellationException())
        assertEquals(ScanInfo.WAITING, scanInfo(null))
        assertEquals(ScanInfo.WAITING, scanInfo(synced.copy(isChainTipFresh = false)))
        assertEquals(ScanInfo.WAITING, scanInfo(restoring.copy(isChainTipFresh = false)))
        assertEquals(ScanInfo.WAITING, scanInfo(synced.copy(blocksRemaining = -1)))
        assertEquals(ScanInfo.ERROR, scanInfo(synced.copy(synchronizerError = failure)))
        assertEquals(ScanInfo.COMPLETE, scanInfo(synced.copy(synchronizerError = cancelled)))
        assertEquals(ScanInfo.RESCAN, scanInfo(restoring.copy(restoringState = WalletRestoringState.RESYNCING)))
        assertEquals(ScanInfo.SYNC, scanInfo(restoring.copy(restoringState = WalletRestoringState.SYNCING)))
        assertEquals(ScanInfo.WAITING, scanInfo(restoring.copy(status = Synchronizer.Status.STOPPED)))
    }

    @Test
    fun activeScanShowsTheChangingGapOnlyWhileItIsKnownAndFresh() {
        val snapshot = mutableStateOf(restoring.copy(blocksRemaining = 2500))
        compose.setContent {
            ZcashTheme { WalletScanSheet(snapshot.value, onSettings = {}) {} }
        }
        compose.onNodeWithText("Blocks behind the network: 2,500").assertIsDisplayed()
        snapshot.value = restoring.copy(restoringState = WalletRestoringState.SYNCING)
        compose.onNodeWithText("Blocks behind the network: 1").assertIsDisplayed()
        for (unavailable in listOf(
            restoring.copy(blocksRemaining = -1),
            restoring.copy(blocksRemaining = 0),
            restoring.copy(isChainTipFresh = false),
            restoring.copy(status = Synchronizer.Status.DISCONNECTED),
        )) {
            snapshot.value = unavailable
            compose.onNodeWithText("Blocks behind", substring = true).assertDoesNotExist()
        }
    }

    @Test
    fun openSheetTracksLossOfConnectionAndCompletionWithoutExposingFunds() {
        val snapshot = mutableStateOf<WalletSnapshot?>(restoring)
        var closed = 0
        var settings = 0
        compose.setContent {
            ZcashTheme(balancesAvailable = false) {
                WalletScanSheet(snapshot.value, onSettings = { settings++ }) { closed++ }
            }
        }
        compose.onNodeWithText("Wallet Restore in Progress").assertIsDisplayed()
        compose.onNodeWithText("Blocks behind", substring = true).assertDoesNotExist()
        snapshot.value = restoring.copy(isChainTipFresh = false)
        compose.onNodeWithText("Waiting for sync status").assertIsDisplayed()
        compose.onNodeWithText("Funds cannot", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Advanced Settings").assertDoesNotExist()
        snapshot.value = restoring.copy(status = Synchronizer.Status.DISCONNECTED)
        compose.onNodeWithText("Wallet Disconnected").assertIsDisplayed()
        compose.onNodeWithText("Keep ZEC Private open", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Sync has paused", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Advanced Settings").performScrollTo().performClick()
        compose.runOnIdle {
            assertEquals(1, settings)
            assertEquals(0, closed)
        }
        snapshot.value = restoring.copy(restoringState = WalletRestoringState.SYNCING)
        compose.onNodeWithText("Advanced Settings").assertDoesNotExist()
        compose.onNodeWithText("Wallet Sync in Progress").assertIsDisplayed()
        compose.onNodeWithText("Sync has paused", substring = true).assertDoesNotExist()
        val synced = restoring.copy(status = Synchronizer.Status.SYNCED)
        snapshot.value = synced
        compose.onNodeWithText("Waiting for sync status").assertIsDisplayed()
        snapshot.value = synced.copy(blocksRemaining = 0)
        compose.onNodeWithText("Wallet synced").assertIsDisplayed()
        compose.onNodeWithText("before your first payment", substring = true).assertIsDisplayed()
        snapshot.value = null
        compose.onNodeWithText("Wallet synced").assertDoesNotExist()
        compose.onNodeWithText("OK").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(1, closed)
    }
}
