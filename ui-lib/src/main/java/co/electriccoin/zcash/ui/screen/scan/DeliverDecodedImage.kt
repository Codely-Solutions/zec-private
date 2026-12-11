package co.electriccoin.zcash.ui.screen.scan

internal suspend fun deliverDecodedImage(
    handler: (ImageToQrCodeResult?) -> Unit,
    decode: suspend () -> ImageToQrCodeResult,
) {
    var decoded = false
    val result = try {
        decode().also { decoded = true }
    } finally {
        if (!decoded) handler(null)
    }
    handler(result)
}
