package co.electriccoin.zcash.ui.screen.home.shieldfunds

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.ShieldAmounts
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h740dp")
class ShieldReviewDialogTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun showsExactProposalBeforeConfirmation() {
        val choices = mutableListOf<Boolean>()
        compose.setContent {
            ZcashTheme {
                ShieldReviewDialog(
                    ShieldAmounts(Zatoshi(250_001), Zatoshi(15_000), Zatoshi(235_001)),
                    approve = { choices += true },
                    cancel = { choices += false },
                )
            }
        }
        for (amount in listOf("0.00250001", "0.00015", "0.00235001")) {
            compose.onNodeWithText(amount, substring = true).assertIsDisplayed()
        }
        assertEquals(emptyList(), choices)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf(false), choices)
        compose.onNodeWithText("Shield").performClick()
        assertEquals(listOf(false, true), choices)
    }
}
