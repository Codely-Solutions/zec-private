package co.electriccoin.zcash.ui.screen.taxexport

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h720dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TaxExportViewTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun failureLeavesExplanationAndRetryVisible() {
        val app = RuntimeEnvironment.getApplication()
        var retries = 0
        val state = TaxExportState(
            text = stringRes(R.string.taxExport_desc, app.getString(R.string.accounts_zashi)),
            exportButton = ButtonState(text = stringRes(R.string.taxExport_download), onClick = { retries++ }),
            onBack = {},
            failed = true
        )
        compose.setContent { ZcashTheme { TaxExportView(state) } }
        compose.onNodeWithText(app.getString(R.string.taxExport_failed)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.taxExport_download)).assertIsDisplayed().performClick()
        assertEquals(1, retries)
    }

    @Test
    fun unavailableFeeExplainsWhyHistoryCannotBeShared() {
        val app = RuntimeEnvironment.getApplication()
        val state = TaxExportState(
            text = stringRes(R.string.taxExport_desc, app.getString(R.string.accounts_zashi)),
            exportButton = ButtonState(text = stringRes(R.string.taxExport_download), onClick = {}),
            onBack = {},
            missingFee = true
        )
        compose.setContent { ZcashTheme { TaxExportView(state) } }
        compose.onNodeWithText(app.getString(R.string.taxExport_missingFee)).assertIsDisplayed()
    }
}
