package co.electriccoin.zcash.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalInspectionMode
import co.electriccoin.zcash.ui.screen.scan.ScanView
import org.robolectric.RuntimeEnvironment
import kotlin.test.assertEquals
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
    @Config(qualifiers = "es-w320dp-h640dp")
    fun cameraFreeImportShowsImageFeedbackAndPaymentPasteWithoutSettings() {
        val events = mutableListOf<String>()
        val feedback = androidx.compose.runtime.mutableStateOf(ScanValidationState.INVALID_IMAGE)
        val host = SnackbarHostState()
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                ScanView(
                    snackbarHostState = host,
                    onBack = {},
                    onScan = { error("camera unavailable") },
                    onImageScan = {},
                    onOpenSettings = { error("no camera settings") },
                    onScanStateChange = {},
                    validationResult = feedback.value,
                    onPaste = { events += "paste" },
                    onPickImage = {
                        events += "image"
                        null
                    },
                    cameraAvailable = false,
                )
            }
        }
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithText(app.getString(R.string.scan_invalidImage)).assertIsDisplayed()
        compose.runOnIdle { feedback.value = ScanValidationState.UNAVAILABLE }
        compose.onNodeWithText(app.getString(R.string.scan_check_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.scan_invalidImage)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.scan_openSettings)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.scan_open_qr_image)).assertIsDisplayed().performClick()
        compose.onNodeWithText(app.getString(R.string.scan_pasteLink)).assertIsDisplayed().performClick()
        assertEquals(listOf("image", "paste"), events)
    }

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
