package co.electriccoin.zcash.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import co.electriccoin.zcash.ui.screen.scan.ScanTag
import androidx.compose.ui.test.performTouchInput
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.scankeystone.model.ScanKeystoneState
import co.electriccoin.zcash.ui.screen.scankeystone.view.ScanKeystoneView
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
    fun cameraFreeImportShowsImageFeedbackAndPaymentPasteWithoutSettings() = verifyFallback()

    @Test
    @Config(qualifiers = "w640dp-h280dp-land")
    fun fallbackWarningClearsTheBackButtonInShortWindows() = verifyFallback()

    private fun verifyFallback() {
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
        val back = compose.onNodeWithContentDescription(app.getString(R.string.general_back))
            .fetchSemanticsNode().boundsInRoot
        val warning = compose.onNodeWithText(app.getString(R.string.scan_invalidImage))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        kotlin.test.assertTrue(warning.top >= back.bottom)
        compose.onNodeWithText(app.getString(co.electriccoin.zcash.ui.design.R.string.general_cancel))
            .performScrollTo()
        compose.runOnIdle { feedback.value = ScanValidationState.UNAVAILABLE }
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.scan_check_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.scan_invalidImage)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.scan_openSettings)).assertDoesNotExist()
        compose.onNodeWithText(app.getString(R.string.scan_open_qr_image))
            .performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.scan_check_unavailable)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.scan_pasteLink))
            .performScrollTo().assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText(app.getString(R.string.scan_check_unavailable)).assertIsDisplayed()
        assertEquals(listOf("image", "paste"), events)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun shortWindowKeepsGalleryAndPasteReachable() {
        val events = mutableListOf<String>()
        val host = SnackbarHostState()
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                ScanView(
                    snackbarHostState = host,
                    onBack = {},
                    onScan = {},
                    onImageScan = {},
                    onOpenSettings = {},
                    onScanStateChange = {},
                    validationResult = ScanValidationState.INVALID_IMAGE,
                    onPaste = { events += "paste" },
                    onPickImage = {
                        events += "image"
                        null
                    },
                )
            }
        }
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithContentDescription(app.getString(R.string.gallery_content_description))
            .assertIsDisplayed().performTouchInput { click() }
        compose.onNodeWithText(app.getString(R.string.scan_pasteLink)).assertIsDisplayed().performTouchInput { click() }
        assertEquals(listOf("image", "paste"), events)
    }

    @Test
    @Config(qualifiers = "w740dp-h360dp-land")
    fun shortWindowShowsKeystoneProgressAndTorch() = verifyStableTarget()

    @Test
    fun portraitKeepsKeystoneTargetDuringProgress() = verifyStableTarget()

    private fun verifyStableTarget() {
        val percent = androidx.compose.runtime.mutableStateOf<Int?>(null)
        val host = SnackbarHostState()
        compose.setContent {
            CompositionLocalProvider(LocalInspectionMode provides true) {
                ScanKeystoneView(
                    snackbarHostState = host,
                    onBack = {},
                    onScan = {},
                    onOpenSettings = {},
                    onScanStateChange = {},
                    validationResult = ScanValidationState.NONE,
                    state = ScanKeystoneState(message = stringRes("Scan signature"), progress = percent.value),
                )
            }
        }
        compose.onNodeWithText("0%").assertDoesNotExist()
        val initial = compose.onNodeWithTag(ScanTag.QR_FRAME).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        compose.runOnIdle { percent.value = 50 }
        val frame = compose.onNodeWithTag(ScanTag.QR_FRAME).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val progress = compose.onNodeWithText("50%").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertEquals(initial, frame)
        kotlin.test.assertTrue(frame.bottom <= progress.top)
        val app = RuntimeEnvironment.getApplication()
        compose.onNodeWithContentDescription(app.getString(R.string.scan_keystone_torch_content_description))
            .assertIsDisplayed()
    }

    @Test
    fun identicalRetriesRevealAnOffscreenWarning() {
        val attempts = mutableListOf<String>()
        compose.setContent {
            ZcashTheme {
                Column(Modifier.height(124.dp).verticalScroll(rememberScrollState())) {
                    ScanBottomItems(
                        validationResult = ScanValidationState.INVALID_IMAGE,
                        scanState = ScanScreenState.Permission,
                        onOpenSettings = {},
                        onBack = {},
                        onImport = { attempts += "photo" },
                        onPaste = { attempts += "paste" },
                    )
                }
            }
        }
        val app = RuntimeEnvironment.getApplication()
        val warning = compose.onNodeWithText(app.getString(R.string.scan_invalidImage))
        for (label in listOf(R.string.scan_open_qr_image, R.string.scan_pasteLink)) {
            compose.onNodeWithText(app.getString(R.string.scan_openSettings)).performScrollTo()
            val action = compose.onNodeWithText(app.getString(label)).performScrollTo().assertIsDisplayed()
            warning.assertIsNotDisplayed()
            action.performClick()
            compose.waitForIdle()
            warning.assertIsDisplayed()
        }
        assertEquals(listOf("photo", "paste"), attempts)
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
