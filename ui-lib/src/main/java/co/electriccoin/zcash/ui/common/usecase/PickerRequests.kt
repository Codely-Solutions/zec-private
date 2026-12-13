package co.electriccoin.zcash.ui.common.usecase

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtActivation
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

private val ORPHAN_CLOSE_RETRY = 500.milliseconds

/** A picker returns a result only after the original picker entry has closed. */
internal class PickerRequests<T : Any>(private val router: NavigationRouter) {
    private val pending = MutableStateFlow<Map<String, Request<T>>>(emptyMap())

    suspend fun open(requestId: String, route: Any, sourceEntryId: String?): T? {
        val caller = router.activeEntry.value?.takeIf {
            it.hostResumed && (sourceEntryId == null || it.id == sourceEntryId)
        } ?: return null
        val response = CompletableDeferred<T?>(currentCoroutineContext().job)
        val request = Request(caller.id, response)
        val replaced = pending.getAndUpdate { waiting ->
            waiting.filterValues { it.callerEntryId != caller.id } + (requestId to request)
        }
        replaced.values.filter { it.callerEntryId == caller.id }.forEach { it.response.complete(null) }
        return try {
            val canOpen = {
                pending.value[requestId] === request && response.isActive &&
                    router.isAtActivation(caller, continuousForeground = true)
            }
            var isFloating = false
            val opened = router.commitFrom(caller.id, canOpen, onCommitted = {
                isFloating = router.activeEntry.value?.let {
                    it.pickerRequestId == requestId && it.isFloatingWindow
                } == true
            }) {
                NavigationCommand.Forward(listOf(route))
            }
            when {
                !opened -> null
                isFloating -> awaitFloatingResponse(caller.id, response)
                else -> response.await()
            }
        } finally {
            pending.update { it - requestId }
            response.cancel()
        }
    }

    private suspend fun awaitFloatingResponse(callerEntryId: String, response: CompletableDeferred<T?>) =
        coroutineScope {
            val dismissed = launch {
                // Opening another hosted destination removes every floating picker above the caller.
                router.activeEntry.first { it != null && it.id != callerEntryId && !it.isFloatingWindow }
                response.complete(null)
            }
            try {
                response.await()
            } finally {
                dismissed.cancel()
            }
        }

    @Composable
    fun Content(requestId: String, entryId: String, content: @Composable () -> Unit) {
        val waiting by pending.collectAsStateWithLifecycle()
        if (waiting[requestId]?.response?.isActive == true) {
            content()
        } else {
            LaunchedEffect(requestId, entryId) { retireOrphan(requestId, entryId) }
        }
    }

    suspend fun retireOrphan(requestId: String, entryId: String) {
        val isOrphan = { pending.value[requestId]?.response?.isActive != true }
        while (isOrphan()) {
            val picker = router.activeEntry.filterNotNull().first {
                it.id == entryId && it.hostResumed && it.pickerRequestId == requestId
            }
            val closed = router.commitFrom(
                entryId,
                isStillAllowed = { isOrphan() && router.isAtActivation(picker, continuousForeground = true) },
            ) { NavigationCommand.Back }
            if (closed) return
            // A queued Back can expire during a pause or behind another navigation command.
            delay(ORPHAN_CLOSE_RETRY)
        }
    }

    suspend fun close(requestId: String, selection: T? = null) {
        val picker = router.activeEntry.value?.takeIf { it.hostResumed && it.pickerRequestId == requestId }
            ?: return
        val response = pending.value[requestId]?.response
        router.commitFrom(
            picker.id,
            isStillAllowed = {
                router.isAtActivation(picker, continuousForeground = true) &&
                    (selection == null || response?.isActive == true)
            },
            onCommitted = { response?.complete(selection) },
        ) { NavigationCommand.Back }
    }

    private data class Request<T>(val callerEntryId: String, val response: CompletableDeferred<T?>)
}
