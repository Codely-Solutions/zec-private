package co.electriccoin.zcash.ui.common.usecase

import android.content.Context
import android.widget.Toast
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.text.StaticLayout
import android.text.TextPaint
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.content.ContextCompat
import co.electriccoin.zcash.ui.design.util.AndroidQrCodeImageGenerator
import co.electriccoin.zcash.ui.design.util.JvmQrCodeGenerator
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.createConfiguration
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class ShareQRUseCase(
    private val shareImageBitmap: ShareImageUseCase,
    private val context: Context
) {
    suspend operator fun invoke(
        qrData: String,
        shareText: StringResource?,
        sharePickerText: StringResource,
        filenamePrefix: String,
        @DrawableRes centerIcon: Int? = null,
        isAllowed: (() -> Boolean)? = null,
    ): Boolean = share(shareText, sharePickerText, filenamePrefix, isAllowed) { render(qrData, centerIcon) }

    internal suspend fun shareDeposit(
        qrData: String,
        shareText: StringResource,
        isAllowed: () -> Boolean,
    ): Boolean = share(shareText, stringRes(R.string.swap_deposit_chooser_title), "swap_deposit_address_", isAllowed) {
        depositImage(render(qrData, null), requireNotNull(it))
    }

    private suspend fun share(
        shareText: StringResource?,
        sharePickerText: StringResource,
        filenamePrefix: String,
        isAllowed: (() -> Boolean)?,
        image: (String?) -> Bitmap,
    ): Boolean {
        val walletToken = shareImageBitmap.captureWalletToken()
        val launched = runCatchingRecoverable {
            withContext(Dispatchers.Default) {
                val caption = shareText?.getString(context)
                shareImageBitmap(
                    shareImageBitmap = image(caption),
                    filePrefix = filenamePrefix,
                    fileSuffix = ".png",
                    shareText = caption,
                    sharePickerText = sharePickerText.getString(context),
                    isAllowed = isAllowed,
                    walletToken = walletToken,
                )
            }
        }.getOrDefault(false)
        if (!launched) {
            withContext(Dispatchers.Main.immediate) {
                runCatchingRecoverable {
                    if (shareImageBitmap.permits(walletToken) && isAllowed?.invoke() != false) {
                        Toast.makeText(context, R.string.qr_share_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        return launched
    }

    @Suppress("MagicNumber")
    private fun render(qrData: String, @DrawableRes centerIcon: Int?): Bitmap {
        val qrCodePixelArray = JvmQrCodeGenerator.generate(data = qrData, sizePixels = QR_SIZE_PX)
        val bitmap =
            AndroidQrCodeImageGenerator
                .generate(
                    bitArray = qrCodePixelArray,
                    sizePixels = QR_SIZE_PX,
                    background = Color.White.toArgb(),
                    foreground = Color.Black.toArgb(),
                ).let {
                    if (centerIcon != null) it.copy(Bitmap.Config.ARGB_8888, true) else it
                }

        if (centerIcon != null) {
            val newContext = createLightThemeContext()
            val drawable = ContextCompat.getDrawable(newContext, centerIcon)
            if (drawable != null) {
                val canvas = Canvas(bitmap)
                val iconRadius = (bitmap.width * .09f).toInt()
                val bitmapRadius = bitmap.width / 2
                val left = bitmapRadius - iconRadius
                val right = bitmapRadius + iconRadius
                val top = bitmapRadius - iconRadius
                val bottom = bitmapRadius + iconRadius
                drawable.setBounds(left, top, right, bottom)
                drawable.draw(canvas)
            }
        }
        return if (centerIcon != null) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
    }

    private fun createLightThemeContext(): Context {
        val newConfiguration = context.resources.configuration.createConfiguration(isDarkTheme = false)
        val newContext = context.createConfigurationContext(newConfiguration)
        return newContext
    }
}

// Image-only targets can drop Android's separate text. Leave the QR and its quiet zone intact.
internal fun depositImage(code: Bitmap, instructions: String): Bitmap {
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.Black.toArgb()
        textSize = DEPOSIT_TEXT_PX
    }
    val width = code.width - DEPOSIT_MARGIN_PX * 2
    val label = StaticLayout.Builder.obtain(instructions, 0, instructions.length, paint, width).build()
    require(label.height in 1..code.height)
    val height = code.height + label.height + DEPOSIT_MARGIN_PX
    val card = Bitmap.createBitmap(code.width, height, Bitmap.Config.ARGB_8888)
    Canvas(card).apply {
        drawColor(Color.White.toArgb())
        drawBitmap(code, 0f, 0f, null)
        translate(DEPOSIT_MARGIN_PX.toFloat(), code.height.toFloat())
        label.draw(this)
    }
    return card
}

private const val DEPOSIT_MARGIN_PX = 64
private const val DEPOSIT_TEXT_PX = 48f
private const val QR_SIZE_PX = 1280
