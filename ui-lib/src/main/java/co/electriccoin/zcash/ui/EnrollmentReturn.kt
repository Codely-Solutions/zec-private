package co.electriccoin.zcash.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive

/** Only the entry that started an import can show its result, even after unlocking or scanning a link. */
class EnrollmentReturn(private val router: NavigationRouter) {
    private val visits = router.origins?.enrollmentVisits
    private val entryId = visits?.value?.entryId

    fun isCurrent(): Boolean = visits == null ||
        visits.value?.let { it.entryId == entryId && it.isCurrent() } == true

    suspend fun show(route: Any, replace: Boolean, owns: () -> Boolean = { true }) {
        if (!owns()) return
        if (visits == null) {
            if (replace) router.replaceAll(route) else router.forward(route)
        } else if (entryId != null) {
            deliver(entryId, visits, route, replace, owns)
        }
    }

    private suspend fun deliver(
        owner: String,
        visits: StateFlow<NavigationOrigin?>,
        route: Any,
        replace: Boolean,
        owns: () -> Boolean,
    ) {
        val caller = currentCoroutineContext()
        val routes = listOf(route)
        val command = if (replace) NavigationCommand.ReplaceAll(routes) else NavigationCommand.Forward(routes)
        var previous: NavigationOrigin? = null
        while (caller.isActive && owns()) {
            val visit = visits.first { it != null && it !== previous && it.entryId == owner && it.isCurrent() }
            val active = { caller.isActive && owns() && visits.value === visit && isCurrent() }
            if (router.deliverFromVisit(owner, active, waitForHost = true) { command }) return
            previous = visit
        }
    }
}

@Composable
internal fun BindEnrollmentVisit(
    router: NavigationRouter,
    entryId: String,
    visit: ScreenVisit?,
    isCurrent: () -> Boolean,
) {
    val allowed = rememberUpdatedState(isCurrent)
    DisposableEffect(router, entryId, visit) {
        val visits = router.origins?.enrollmentVisits
        val owner = visit?.let { NavigationOrigin(entryId) { it.isCurrent() && allowed.value() } }
        visits?.value = owner
        onDispose { visits?.compareAndSet(owner, null) }
    }
}
