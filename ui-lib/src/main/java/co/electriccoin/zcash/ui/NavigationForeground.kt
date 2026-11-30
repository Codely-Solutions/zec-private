package co.electriccoin.zcash.ui

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

fun NavigationRouter.isForegroundAtEntry(sourceEntryId: String?): Boolean =
    sourceEntryId == null || activeEntry.value?.let { it.id == sourceEntryId && it.hostResumed } == true

internal fun NavigationRouter.isAtActivation(origin: ActiveNavigationEntry?, continuousForeground: Boolean = false) =
    origin == null || activeEntry.value?.takeIf { it.id == origin.id }?.let {
        if (continuousForeground) it.hostResumed && it.foregroundActivation == origin.foregroundActivation
        else it.routeActivation == origin.routeActivation
    } == true

/** Waits for the owning entry after a system activity returns, or stops when that entry is replaced. */
suspend fun NavigationRouter.awaitForegroundAtEntry(sourceEntryId: String?): Boolean =
    sourceEntryId == null ||
        activeEntry.first { it == null || it.id != sourceEntryId || it.hostResumed }?.id == sourceEntryId

/** Waits for the system authentication return while the app, route and original owner stay current. */
internal suspend fun NavigationRouter.awaitForegroundAfterAuthentication(
    sourceEntryId: String,
    appForeground: Flow<Boolean>,
    authorizationChanges: Flow<Unit>,
    isAllowed: () -> Boolean,
): Boolean =
    combine(activeEntry, appForeground, authorizationChanges) { entry, inForeground, _ ->
        when {
            entry?.id != sourceEntryId || !inForeground || !isAllowed() -> false
            entry.hostResumed -> true
            else -> null
        }
    }.filterNotNull().first()
