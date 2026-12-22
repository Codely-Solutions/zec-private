package co.electriccoin.zcash.ui.screen.scan

import android.graphics.Matrix
import androidx.camera.core.ImageAnalysis
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import co.electriccoin.zcash.ui.screen.scan.util.QrCodeAnalyzerImpl
import co.electriccoin.zcash.ui.screen.scankeystone.view.FramePosition
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

@Composable
internal fun ImageAnalysis.qrCodeFlow(framePosition: FramePosition, sensorToView: () -> Matrix?): Flow<String?> {
    val context = LocalContext.current
    val target by rememberUpdatedState(framePosition)
    val transform by rememberUpdatedState(sensorToView)

    return remember(this, context) {
        callbackFlow {
            val analyzer = QrCodeAnalyzerImpl(
                onQrCodeScanned = { trySend(it) },
                onEmptyFrame = { trySend(null) },
            )
            try {
                setAnalyzer(
                    ContextCompat.getMainExecutor(context),
                    analyzer.withScanTarget({ target }, { transform() }),
                )
                awaitClose()
            } finally {
                try {
                    clearAnalyzer()
                } finally {
                    analyzer.close()
                }
            }
        }
    }
}
