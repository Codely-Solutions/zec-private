package co.electriccoin.zcash.ui.screen.scan

internal data class FramePosition(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float = right - left
    val height: Float = bottom - top
}
