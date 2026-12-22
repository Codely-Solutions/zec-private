package co.electriccoin.zcash.ui.screen.scankeystone.view

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/** Keep rotating frames responsive and let an unchanged QR retry after a transient consumer failure. */
internal fun Flow<String>.withVisibleFrameRetries(
    elapsed: () -> Duration = TimeSource.Monotonic.markNow()::elapsedNow,
): Flow<String> = flow {
    var previous: String? = null
    var lastDelivery = Duration.ZERO
    collect { frame ->
        val now = elapsed()
        if (frame != previous || now - lastDelivery >= REPEAT_DELAY) {
            previous = frame
            lastDelivery = now
            emit(frame)
        }
    }
}

private val REPEAT_DELAY = 500.milliseconds
