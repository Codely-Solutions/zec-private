package co.electriccoin.zcash.ui.screen.scan

import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow

/** Offers distinct detections without queuing work behind an active scan in this foreground visit. */
internal suspend fun Flow<String?>.deliverCameraDetections(
    canDeliver: () -> Boolean,
    onDetection: (String, () -> Boolean) -> Job?,
) {
    var lastDelivered: String? = null
    var running: Job? = null
    collect { result ->
        if (result == null) {
            lastDelivered = null
        } else if (result != lastDelivered && running?.isActive != true && canDeliver()) {
            running = onDetection(result, canDeliver)
            if (running != null) lastDelivered = result
        }
    }
}
