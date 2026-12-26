package co.electriccoin.zcash.ui.screen.scankeystone.e2e

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import co.electriccoin.zcash.ui.BuildConfig
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import java.io.File

/** A debug harness appends synthetic frames to a private file before and during a simulator scan. */
object E2eKeystoneQrFrameSource {
    private const val INBOX_FILE_NAME = "e2e_keystone_scan_inbox.txt"
    private const val POLL_INTERVAL_MS = 250L

    fun inboxFile(context: Context): File = File(context.filesDir, INBOX_FILE_NAME)

    fun isEnabled(context: Context): Boolean = BuildConfig.DEBUG && inboxFile(context).exists()

    @Composable
    fun Compose(onScan: (String) -> Unit) {
        val context = LocalContext.current
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val deliver by rememberUpdatedState(onScan)
        LaunchedEffect(context, lifecycle) {
            var delivered = 0
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (true) {
                    delay(POLL_INTERVAL_MS)
                    val lines = readFrames(context)
                    for (index in delivered until lines.size) {
                        val frame = lines[index].trim()
                        if (frame.isNotEmpty()) deliver(frame)
                        delivered = index + 1
                    }
                }
            }
        }
    }

    private fun readFrames(context: Context): List<String> =
        try {
            inboxFile(context).readLines()
        } catch (_: java.io.IOException) {
            emptyList()
        }
}
