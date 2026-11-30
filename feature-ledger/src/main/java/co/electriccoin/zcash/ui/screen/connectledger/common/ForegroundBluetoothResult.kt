package co.electriccoin.zcash.ui.screen.connectledger.common

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.awaitForegroundAtEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Android may return an enable-Bluetooth result before the originating Activity resumes. */
internal class ForegroundBluetoothResult(
    private val scope: CoroutineScope,
    private val router: NavigationRouter,
    private val sourceEntryId: String?,
    private val canDeliver: () -> Boolean,
) {
    private var pending: Job? = null

    fun deliver(result: () -> Unit) {
        if (pending?.isActive == true) return
        pending = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (router.awaitForegroundAtEntry(sourceEntryId) && canDeliver()) result()
        }
    }

    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
