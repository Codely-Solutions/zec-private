package co.electriccoin.zcash.ui

import kotlinx.coroutines.currentCoroutineContext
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
            return
        }
        val owner = entryId ?: return
        val caller = currentCoroutineContext()
        val routes = listOf(route)
        val command = if (replace) NavigationCommand.ReplaceAll(routes) else NavigationCommand.Forward(routes)
        var previous: NavigationOrigin? = null
        while (caller.isActive && owns()) {
            val visit = visits.first { it != null && it !== previous && it.entryId == owner && it.isCurrent() }
            val active = { caller.isActive && owns() && visits.value === visit && isCurrent() }
            if (router.deliverFromVisit(owner, active) { command }) return
            previous = visit
        }
    }
}
