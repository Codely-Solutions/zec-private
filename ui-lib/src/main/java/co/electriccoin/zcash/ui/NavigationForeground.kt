package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

fun NavigationRouter.isForegroundAtEntry(sourceEntryId: String?): Boolean =
    sourceEntryId == null || activeEntry.value?.let { it.id == sourceEntryId && it.hostResumed } == true

fun NavigationRouter.isAtActivation(origin: ActiveNavigationEntry?, continuousForeground: Boolean = false) =
    origin == null || activeEntry.value?.takeIf { it.id == origin.id }?.let {
        if (continuousForeground) it.hostResumed && it.foregroundActivation == origin.foregroundActivation
        else it.routeActivation == origin.routeActivation
    } == true

/** Recognizes the same navigation visit while its host is being recreated. */
fun NavigationRouter.retainsVisit(visit: ActiveNavigationEntry): Boolean =
    (activeEntry.value ?: (this as? NavigationRouterImpl)?.recreatingEntry)?.let {
        it.id == visit.id && it.routeActivation == visit.routeActivation
    } == true

/** Captures a user action before it queues work for the current foreground visit. */
internal fun NavigationRouter.captureForegroundAction(sourceEntryId: String?): (() -> Boolean)? {
    if (sourceEntryId == null) return { true }
    return captureForegroundAction(sourceEntryId, activeEntry.value)
}

internal fun NavigationRouter.captureForegroundAction(
    sourceEntryId: String?,
    displayedEntry: ActiveNavigationEntry?,
): (() -> Boolean)? {
    if (sourceEntryId == null) return { true }
    return displayedEntry?.takeIf { it.id == sourceEntryId && it.hostResumed }?.let { origin ->
        { isAtActivation(origin, continuousForeground = true) }
    }
}

/** Keeps a wallet action with its original unlocked foreground visit. */
fun NavigationRouter.captureWalletScreenAction(
    sourceEntryId: String?,
    access: AppAccessSession,
): (() -> Boolean)? {
    val permits = access.captureCurrentGrant()
    val entry = sourceEntryId?.let { activeEntry.value }
    val ownsSource = sourceEntryId == null || entry?.let { it.id == sourceEntryId && it.hostResumed } == true
    if (!permits() || !ownsSource) return null
    return { permits() && isAtActivation(entry, continuousForeground = true) }
}

fun NavigationRouter.walletScreenActionChanges(sourceEntryId: String?, access: AppAccessSession): Flow<Unit> =
    if (sourceEntryId == null) access.grantChanges() else merge(access.grantChanges(), activeEntry.map { })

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
    expectedVisit: ActiveNavigationEntry? = null,
): Boolean =
    combine(activeEntry, appForeground, authorizationChanges) { entry, inForeground, _ ->
        val ownsEntry = expectedVisit?.let { retainsVisit(it) } ?: (entry?.id == sourceEntryId)
        when {
            !ownsEntry || !inForeground || !isAllowed() -> false
            entry?.hostResumed == true -> true
            else -> null
        }
    }.filterNotNull().first()
