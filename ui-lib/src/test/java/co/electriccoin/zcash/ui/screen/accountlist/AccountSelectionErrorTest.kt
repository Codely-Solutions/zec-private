package co.electriccoin.zcash.ui.screen.accountlist

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es-w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AccountSelectionErrorTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun cancelKeepsTheCurrentWalletAndOnlyExplicitRetryRepeatsTheWrite() {
        val visible = mutableStateOf(true)
        var retries = 0
        val error = accountSelectionError(dismiss = { visible.value = false }) { retries++ }
        compose.setContent {
            ZcashTheme {
                if (visible.value) AppAlertDialog(error)
            }
        }
        compose.onNodeWithText("Tu billetera actual sigue seleccionada.").assertIsDisplayed()
        compose.onNodeWithText("Cancelar").assertIsDisplayed().performClick()
        compose.onNodeWithText("Reintentar").assertDoesNotExist()
        assertEquals(0, retries)
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("Reintentar").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, retries) }
    }
}
