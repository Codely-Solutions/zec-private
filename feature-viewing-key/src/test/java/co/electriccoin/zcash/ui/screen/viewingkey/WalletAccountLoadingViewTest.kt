package co.electriccoin.zcash.ui.screen.viewingkey

import android.graphics.Bitmap
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.platform.app.InstrumentationRegistry
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsState
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsView
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletState
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletView
import co.electriccoin.zcash.ui.screen.viewingkey.addaccount.AddVKAccountTag
import co.electriccoin.zcash.ui.screen.viewingkey.addaccount.addAccount
import co.electriccoin.zcash.viewingkey.R
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.assertTrue
import co.electriccoin.zcash.ui.R as WalletR
import co.electriccoin.zcash.ui.design.R as DesignR

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-rUS-w360dp-h640dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WalletAccountLoadingViewTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun loadingSheetShowsProgressAndDismissWhileAccountActionsAreUnavailable() {
        var dismissed = false
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                WalletOptionsView(
                    WalletOptionsState.addAccount(
                        canConnectHardwareWallet = true,
                        onConnectHardwareWalletClick = { error("Accounts have not loaded") },
                        onImportClick = { error("Accounts have not loaded") },
                        onBack = { dismissed = true },
                        isLoading = true,
                    )
                )
            }
        }
        compose.onNodeWithTag(AddVKAccountTag.CONNECT_HARDWARE_WALLET).assertDoesNotExist()
        compose.onNodeWithTag(AddVKAccountTag.IMPORT_VIEWING_KEY).assertDoesNotExist()
        compose.onNode(progress).assertIsDisplayed()
        capture("add-account-loading")

        val dismiss = RuntimeEnvironment.getApplication().getString(R.string.view_only_add_account_dismiss)
        compose.onNodeWithText(dismiss).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun restoredHardwareOptionsShowDismissWhileTheNamedAccountLoads() {
        var dismissed = false
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                WalletOptionsView(
                    WalletOptionsState.create(
                        isLedger = true,
                        onDisconnectClick = { error("Account has not loaded") },
                        onBack = { dismissed = true },
                        isLoading = true,
                    )
                )
            }
        }
        val application = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(application.getString(WalletR.string.hwWallet_options_disconnect_title))
            .assertDoesNotExist()
        compose.onNode(progress).assertIsDisplayed()
        capture("hardware-options-loading")
        compose.onNodeWithText(application.getString(DesignR.string.general_dismiss))
            .assertIsDisplayed()
            .performClick()
        compose.runOnIdle { assertTrue(dismissed) }
    }

    @Test
    fun hardwarePickerShowsProgressWithoutVendorCards() {
        compose.setContent {
            ZcashTheme(appearanceMode = AppearanceMode.DARK) {
                ChooseHWWalletView(ChooseHWWalletState.preview.copy(cards = emptyList(), isLoading = true))
            }
        }
        compose.onNodeWithTag(ChooseHWWalletState.preview.cards.first().testTag).assertDoesNotExist()
        compose.onNode(progress).assertIsDisplayed()
        capture("hardware-picker-loading")
    }

    private fun capture(name: String) {
        val directory = System.getProperty("private.review.captureDir")?.let(::File) ?: return
        check(directory.isDirectory || directory.mkdirs())
        compose.waitForIdle()
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        try {
            File(directory, "$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private val progress = SemanticsMatcher.expectValue(
        SemanticsProperties.ProgressBarRangeInfo,
        ProgressBarRangeInfo.Indeterminate,
    )
}
