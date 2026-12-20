package co.electriccoin.zcash.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.scan.ScanBottomItems
import co.electriccoin.zcash.ui.screen.scan.ScanScreenState
import co.electriccoin.zcash.ui.screen.scan.ScanValidationState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
class ScanWarningTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun scannerReportsItsWarningAsTextWithoutADuplicateIconAnnouncement() {
        val warning = "Fixture invalid scan"
        compose.setContent {
            ZcashTheme {
                ScanBottomItems(
                    validationResult = ScanValidationState.INVALID,
                    scanState = ScanScreenState.Scanning,
                    onOpenSettings = {},
                    onBack = {},
                    invalidQrText = warning,
                )
            }
        }
        compose.onNodeWithText(warning).assertExists()
        compose.onNodeWithContentDescription(warning, useUnmergedTree = true).assertDoesNotExist()
    }
}
