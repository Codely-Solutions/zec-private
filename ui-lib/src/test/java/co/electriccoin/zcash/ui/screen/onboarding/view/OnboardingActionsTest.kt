package co.electriccoin.zcash.ui.screen.onboarding.view

import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.WalletInitializationState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingActionsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun walletActionsAreDisabledUntilTheOnboardingEntryCanAcceptThem() {
        val interactive = mutableStateOf(false)
        val initialization = mutableStateOf(WalletInitializationState.IDLE)
        val accepted = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                Onboarding(
                    onImportWallet = { accepted += "restore" },
                    onCreateWallet = { accepted += "create" },
                    onContinueWallet = { accepted += "continue" },
                    onRetrySetup = { accepted += "retry" },
                    initialization = initialization.value,
                    actionsEnabled = interactive.value,
                )
            }
        }
        val create = compose.onNodeWithTag(OnboardingTags.CREATE_NEW_WALLET)
        val restore = compose.onNodeWithTag(OnboardingTags.RESTORE_EXISTING_WALLET)
        create.assertIsNotEnabled()
        restore.assertIsNotEnabled()
        compose.runOnIdle { interactive.value = true }
        create.assertIsEnabled().performClick()
        restore.assertIsEnabled().performClick()

        compose.runOnIdle {
            initialization.value = WalletInitializationState.INCOMPLETE
            interactive.value = false
        }
        val continueSetup = compose.onNodeWithTag(OnboardingTags.CONTINUE_WALLET_SETUP)
        continueSetup.assertIsNotEnabled()
        compose.runOnIdle { interactive.value = true }
        continueSetup.assertIsEnabled().performClick()

        compose.runOnIdle {
            initialization.value = WalletInitializationState.FAILED
            interactive.value = false
        }
        val retrySetup = compose.onNodeWithText(compose.activity.getString(R.string.wallet_initialization_retry))
        retrySetup.assertIsNotEnabled()
        compose.runOnIdle { interactive.value = true }
        retrySetup.assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(listOf("create", "restore", "continue", "retry"), accepted) }
    }
}
