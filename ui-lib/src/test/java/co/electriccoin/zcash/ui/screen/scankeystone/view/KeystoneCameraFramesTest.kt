package co.electriccoin.zcash.ui.screen.scankeystone.view

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds

@OptIn(ExperimentalCoroutinesApi::class)
class KeystoneCameraFramesTest {
    @Test
    fun visibleCodeCanRetryAndDifferentAnimatedFramesAreDeliveredImmediately() = runTest {
        val results = mutableListOf<Pair<Long, String>>()
        val camera = flow {
            emit("static")
            delay(100)
            emit("static")
            delay(400)
            emit("static")
            delay(10)
            emit("animated-1")
            delay(10)
            emit("animated-2")
            delay(10)
            emit("animated-1")
        }
        camera.withVisibleFrameRetries { testScheduler.currentTime.milliseconds }.collect {
            results += testScheduler.currentTime to it
        }
        assertEquals(
            listOf(0L to "static", 500L to "static", 510L to "animated-1", 520L to "animated-2", 530L to "animated-1"),
            results,
        )
    }
}
