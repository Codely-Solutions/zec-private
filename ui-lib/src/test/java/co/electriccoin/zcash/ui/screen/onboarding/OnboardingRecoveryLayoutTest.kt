package co.electriccoin.zcash.ui.screen.onboarding

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.onboarding.view.Onboarding
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OnboardingRecoveryLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun storedSetupOffersOnlyTheContinueAction() {
        val application = RuntimeEnvironment.getApplication()
        var continued = 0
        compose.setContent {
            ZcashTheme {
                Onboarding(
                    onImportWallet = { error("Unexpected import") },
                    onCreateWallet = { error("Unexpected creation") },
                    continueWalletSetup = { continued++ },
                )
            }
        }

        val restore = application.getString(R.string.plainOnboarding_button_restoreWallet)
        val create = application.getString(R.string.plainOnboarding_button_createNewWallet)
        compose.onNodeWithText(restore, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText(create, ignoreCase = true).assertDoesNotExist()
        compose.onNodeWithText(application.getString(R.string.wallet_initialization_continue), ignoreCase = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        compose.runOnIdle { assertEquals(1, continued) }
    }
}
