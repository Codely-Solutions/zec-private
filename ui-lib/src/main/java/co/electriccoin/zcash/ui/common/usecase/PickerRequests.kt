package co.electriccoin.zcash.ui.common.usecase

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.rememberScreenVisit
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.koin.compose.koinInject

/** Register before opening. Only a successful return to the entry below the picker can deliver a result. */
internal class PickerRequests<T : Any>(private val router: NavigationRouter) {
    private class Request<T>(val ownerId: String, val next: ((T) -> Any)?) {
        val result = CompletableDeferred<T?>()
        var dismiss: (((() -> Any)?) -> Boolean)? = null
        var returning = false
    }

    private val waiting = MutableStateFlow<Map<String, Request<T>>>(emptyMap())

    suspend fun open(id: String, args: Any, next: ((T) -> Any)? = null): T? {
        val origins = router.origins
        val origin = origins?.captureOrigin(args::class) ?: return null
        val request = Request<T>(origin.entryId, next)
        waiting.update { it + (id to request) }
        return try {
            val opened = router.deliverFromVisit(origin.entryId, origin.isCurrent) {
                origins.track(args) {
                    if (!request.returning) request.result.complete(null)
                }
                NavigationCommand.Forward(listOf(args))
            }
            if (opened) request.result.await() else null
        } finally {
            origins.forget(args)
            waiting.update { if (it[id] === request) it - id else it }
            request.result.cancel()
        }
    }

    fun attach(id: String, dismiss: ((() -> Any)?) -> Boolean): () -> Unit {
        val request = waiting.value[id] ?: return {}
        request.dismiss = dismiss
        return { if (request.dismiss === dismiss) request.dismiss = null }
    }

    fun finish(id: String, result: T?) {
        complete(id, result)
    }

    fun complete(id: String, result: T?, redirect: (() -> Any)? = null): Boolean {
        val request = waiting.value[id] ?: return false
        return deliver(request, result, redirect)
    }

    private fun deliver(request: Request<T>, result: T?, redirect: (() -> Any)?): Boolean {
        val dismiss = request.dismiss?.takeIf { !request.returning && request.result.isActive } ?: return false
        val next = request.next
        val route = if (next != null && result != null) ({ next(result) }) else redirect
        request.returning = true
        return try {
            dismiss(route) && request.result.complete(result)
        } finally {
            request.returning = false
        }
    }

    @Composable
    fun Present(
        id: String,
        controller: NavController,
        entry: NavBackStackEntry,
        content: @Composable (PickerVisit) -> Unit,
    ) {
        val pending by waiting.collectAsStateWithLifecycle()
        val request = pending[id]
        val resumed = rememberScreenVisit(entry)
        if (request == null) {
            LaunchedEffect(resumed, entry) {
                if (resumed?.isCurrent() == true && waiting.value[id] == null) controller.dismissOrphan(entry)
            }
            return
        }
        val access = koinInject<AppAccessSession>()
        val grant = access.grant.collectAsStateWithLifecycle().value
        val owner = remember(entry, resumed) { controller.previousBackStackEntry }
        val visit = remember(request, resumed, owner, grant) {
            PickerVisit(entry.id, resumed) {
                resumed?.isCurrent() == true && access.permits(grant) &&
                    waiting.value[id] === request && request.result.isActive &&
                    owner?.id == request.ownerId && controller.currentBackStackEntry === entry &&
                    controller.previousBackStackEntry === owner
            }
        }
        DisposableEffect(visit) {
            val detach = attach(id) { next ->
                val returned = visit.current() && controller.returnFromPicker(entry, owner)
                if (returned && next != null) controller.navigate(next())
                returned
            }
            onDispose { detach() }
        }
        content(visit)
    }
}

internal fun NavController.dismissOrphan(entry: NavBackStackEntry): Boolean =
    currentBackStackEntry === entry && popBackStack()

internal fun NavController.returnFromPicker(entry: NavBackStackEntry, owner: NavBackStackEntry?): Boolean =
    owner != null && currentBackStackEntry === entry && previousBackStackEntry === owner &&
        popBackStack() && currentBackStackEntry === owner

internal class PickerVisit(
    val entryId: String,
    val resumed: co.electriccoin.zcash.ui.ScreenVisit? = null,
    val current: () -> Boolean,
) {
    fun guard(action: () -> Unit): () -> Unit = { if (current()) action() }
}
