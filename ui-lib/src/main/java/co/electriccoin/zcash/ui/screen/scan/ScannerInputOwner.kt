package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.awaitForegroundAfterAuthentication
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.walletScreenActionChanges
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map

/** The wallet screen and unlock grant that originated a scanner input. */
class ScannerInputOwner(
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val sourceEntryId: String,
) {
    private var galleryRequest: GalleryScanRequest? = null

    fun captureForegroundAction(): (() -> Boolean)? =
        navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess)

    internal suspend fun awaitCameraDelivery(): () -> Boolean =
        combine(navigationRouter.activeEntry, appAccess.grantChanges()) { _, _ ->
            captureForegroundAction()
        }.filterNotNull().first()

    internal fun galleryStartChanges() =
        navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess).map { captureForegroundAction() }

    internal fun beginGalleryRequest(canStart: () -> Boolean = { true }): Boolean {
        val visit = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId && it.hostResumed }
        val admits = appAccess.captureCurrentGrant()
        val permitsLaunch = admits() && canStart()
        if (galleryRequest != null || visit == null || !permitsLaunch) return false
        galleryRequest = GalleryScanRequest(navigationRouter, appAccess, visit, admits)
        return true
    }

    internal fun takeGalleryRequest(): GalleryScanRequest? =
        galleryRequest.also { galleryRequest = null }
}

/** Allows the picker to pause the host and keeps its result with the same route and app grant. */
internal class GalleryScanRequest(
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val visit: ActiveNavigationEntry,
    private val admits: () -> Boolean,
) {
    suspend fun awaitResultDelivery(): (() -> Boolean)? {
        val resumed = navigationRouter.awaitForegroundAfterAuthentication(
            sourceEntryId = visit.id,
            appForeground = flowOf(true),
            authorizationChanges = appAccess.grantChanges(),
            isAllowed = admits,
            expectedVisit = visit,
        )
        if (!resumed) return null
        val foreground = navigationRouter.activeEntry.value?.takeIf {
            it.id == visit.id && it.routeActivation == visit.routeActivation && it.hostResumed
        }
        return foreground?.let { owner ->
            { admits() && navigationRouter.isAtActivation(owner, continuousForeground = true) }
        }
    }
}
