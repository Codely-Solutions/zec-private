package co.electriccoin.zcash.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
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
            val routes = listOf(route)
            val command = if (replace) NavigationCommand.ReplaceAll(routes) else NavigationCommand.Forward(routes)
            router.deliverAccountResult(entryId, visits, owns) { command }
        }
    }
}

/** A completed removal belongs to its original screen, even if the host was locked during deletion. */
suspend fun NavigationRouter.finishAccountRemoval(entryId: String, command: NavigationCommand) {
    val visits = origins?.enrollmentVisits
    if (visits != null) {
        deliverAccountResult(entryId, visits) { command }
        return
    }
    when (command) {
        NavigationCommand.Back -> back()
        NavigationCommand.BackToRoot -> backToRoot()
        is NavigationCommand.BackTo -> backTo(command.route)
        else -> error("Expected an account return")
    }
}

internal suspend fun NavigationRouter.deliverAccountResult(
    owner: String,
    visits: StateFlow<NavigationOrigin?>,
    owns: () -> Boolean = { true },
    command: () -> NavigationCommand,
) {
    val caller = currentCoroutineContext()
    var previous: NavigationOrigin? = null
    while (caller.isActive && owns()) {
        val visit = visits.filterNotNull().first { it !== previous && it.entryId == owner && it.isCurrent() }
        val active = { caller.isActive && owns() && visits.value === visit && visit.isCurrent() }
        if (deliverFromVisit(owner, active, waitForHost = true, command = command)) return
        previous = visit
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
