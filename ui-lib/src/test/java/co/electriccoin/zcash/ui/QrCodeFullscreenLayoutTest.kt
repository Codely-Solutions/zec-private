package co.electriccoin.zcash.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import co.electriccoin.zcash.receive.AddressQrText
import co.electriccoin.zcash.ui.design.component.QrCodeDefaults
import co.electriccoin.zcash.ui.design.component.QrState
import co.electriccoin.zcash.ui.design.component.ZashiQr
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.request.view.RequestPaymentQr
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.decoder.Decoder
import com.google.zxing.qrcode.decoder.QRCodeDecoderMetaData
import com.google.zxing.qrcode.detector.Detector
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h780dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class QrCodeFullscreenLayoutTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun compactAddressTextExpandsAndCopiesTheOriginalPayload() {
        val address = "0123456789xabcdefghij"
        val copied = mutableListOf<String>()
        compose.setContent {
            AddressQrText(
                address, true, TextStyle.Default, copied::add, "Show full address", "Shorten address", "Copy address"
            )
        }

        val compact = compose.onNodeWithText("0123456789...abcdefghij")
        compact.performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.onNodeWithText("Show full address").performClick()
        compose.onNodeWithText(address).assertExists()
        compose.onNodeWithText("Shorten address").performClick()
        compact.assertExists()
        compose.runOnIdle { assertEquals(listOf(address), copied) }
    }

    @Test
    fun expandingBringsTheEndOfTheAddressIntoView() {
        val address = "u1" + "abcde".repeat(32)
        compose.setContent {
            Column(Modifier.width(280.dp).height(200.dp).verticalScroll(rememberScrollState())) {
                Spacer(Modifier.height(140.dp))
                AddressQrText(address, true, TextStyle(fontSize = 12.sp), {}, "Show", "Shorten", "Copy")
            }
        }
        compose.onNodeWithText("Show").performClick()
        compose.onNodeWithText("Shorten", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun publicAddressWrapsWithoutDroppingTheSuffix() {
        val address = "t1" + "7".repeat(33)
        val copied = mutableListOf<String>()
        compose.setContent {
            AddressQrText(
                address, false, TextStyle(fontSize = 24.sp), copied::add,
                "Show", "Shorten", "Copy", Modifier.width(160.dp)
            )
        }
        compose.onNodeWithText(address).performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.runOnIdle { assertEquals(listOf(address), copied) }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(address).performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        val layout = layouts.single()
        assertTrue(layout.lineCount > 2)
        assertFalse(layout.hasVisualOverflow)
        assertEquals(address.length, layout.getLineEnd(layout.lineCount - 1))
        compose.onNodeWithText("Show").assertDoesNotExist()
    }

    @Test
    @Suppress("DEPRECATION")
    fun dismissingFullscreenShowsTheLatestInlineQrData() {
        val firstReceiver = "synthetic-receive-first"
        val rotatedReceiver = "synthetic-receive-rotated"
        val data = mutableStateOf(firstReceiver)
        compose.setContent {
            ZcashTheme {
                ZashiQr(
                    state = QrState(data.value),
                    modifier = Modifier.testTag(INLINE_QR),
                    qrSize = 180.dp,
                    colors = QrCodeDefaults.colors(Color.White, Color.Black),
                )
            }
        }
        assertEquals(firstReceiver, inlineContents())
        compose.onNodeWithTag(INLINE_QR).performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNode(isDialog()).assertExists()

        compose.runOnIdle { data.value = rotatedReceiver }
        compose.runOnIdle { requireNotNull(ShadowDialog.getLatestDialog()).onBackPressed() }

        compose.onNode(isDialog()).assertDoesNotExist()
        assertEquals(rotatedReceiver, inlineContents())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-night")
    fun depositQrDecodesInNightModeWithoutInvertingTheImage() {
        val deposit = "synthetic-deposit-address"
        compose.setContent {
            ZcashTheme {
                ZashiQr(state = QrState(deposit), modifier = Modifier.testTag(INLINE_QR))
            }
        }
        assertEquals(deposit, inlineContents())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight")
    fun paymentLinkSurvivesTheShieldedIconOnSmallScreens() {
        val payment = "zcash:u1" + "a".repeat(139) + "?amount=0.00000001&memo=THVuY2g"
        compose.setContent {
            ZcashTheme {
                ZashiQr(
                    state = QrState(payment, centerImage = R.drawable.ic_zec_qr_shielded),
                    modifier = Modifier.testTag(INLINE_QR),
                )
            }
        }
        assertEquals(payment, inlineContents())
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight-mdpi")
    fun maximumMessageScansOnCompactRequestScreen() = requestCode()

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight-xhdpi")
    fun maximumMessageScansOnCompactHighDensityRequestScreen() = requestCode()

    private fun requestCode() {
        val memo = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(512) { 65 })
        val payment = "zcash:u1" + "a".repeat(139) + "?amount=0.00000001&memo=" + memo
        compose.setContent {
            ZcashTheme {
                // 320 dp screen less the Request screen's 24 dp margins.
                Column(Modifier.width(272.dp)) {
                    RequestPaymentQr(
                        state = QrState(payment, centerImage = R.drawable.ic_zec_qr_shielded),
                        modifier = Modifier.testTag(INLINE_QR),
                    )
                }
            }
        }
        assertEquals(payment, inlineContents())
    }

    @Test
    fun hidingARevealedKeyClosesItsFullscreenDialog() {
        val hidden = mutableStateOf(false)
        compose.setContent {
            ZcashTheme {
                ZashiQr(
                    state = QrState(if (hidden.value) "placeholder" else "synthetic-key", isBlurred = hidden.value),
                    modifier = Modifier.testTag(INLINE_QR),
                    qrSize = 180.dp,
                )
            }
        }
        compose.onNodeWithTag(INLINE_QR).performSemanticsAction(SemanticsActions.OnClick) { it() }
        compose.onNode(isDialog()).assertExists()
        compose.runOnIdle { hidden.value = true }
        compose.onNode(isDialog()).assertDoesNotExist()
    }

    private fun inlineContents(): String {
        val bitmap = compose.onNodeWithTag(INLINE_QR).captureToImage().asAndroidBitmap()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val source = RGBLuminanceSource(bitmap.width, bitmap.height, pixels)
        val bits = Detector(BinaryBitmap(HybridBinarizer(source)).blackMatrix).detect().bits
        val mirrored = com.google.zxing.common.BitMatrix(bits.width)
        for (y in 0 until bits.height) {
            for (x in 0 until bits.width) {
                if (bits[x, y]) mirrored.set(y, x)
            }
        }
        val control = Decoder().decode(mirrored)
        assertTrue((control.other as? QRCodeDecoderMetaData)?.isMirrored == true)
        val decoded = Decoder().decode(bits)
        assertFalse((decoded.other as? QRCodeDecoderMetaData)?.isMirrored == true)
        return decoded.text
    }

    private companion object {
        const val INLINE_QR = "inline-qr"
    }
}
