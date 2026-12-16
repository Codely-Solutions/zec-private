package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.awaitForegroundAfterAuthentication
import co.electriccoin.zcash.ui.captureWalletScreenAction
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.retainsVisit
import co.electriccoin.zcash.ui.walletScreenActionChanges
import kotlinx.coroutines.Job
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
    private var decodingRequest: GalleryScanRequest? = null
    private var cameraEpoch = 0L
    private var cameraWork: Job? = null

    private val galleryOwnsInput: Boolean
        get() = galleryRequest?.ownsVisit() == true || decodingRequest?.ownsVisit() == true

    fun captureForegroundAction(): (() -> Boolean)? =
        navigationRouter.captureWalletScreenAction(sourceEntryId, appAccess)

    internal suspend fun awaitCameraDelivery(): () -> Boolean {
        val canDeliver = combine(navigationRouter.activeEntry, appAccess.grantChanges()) { _, _ ->
            captureForegroundAction()
        }.filterNotNull().first()
        return { canDeliver() && !galleryOwnsInput }
    }

    internal fun captureCameraDelivery(canDeliver: () -> Boolean): () -> Boolean {
        val epoch = cameraEpoch
        return { cameraEpoch == epoch && canDeliver() }
    }

    internal fun deliverCameraScan(canOffer: () -> Boolean, offer: (() -> Boolean) -> Job?): Job? {
        val canDeliver = captureCameraDelivery(canOffer)
        if (!canDeliver()) return null
        cameraWork?.cancel()
        return offer(canDeliver).also { cameraWork = it }
    }

    internal fun galleryStartChanges() =
        navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess).map { captureForegroundAction() }

    internal fun beginGalleryRequest(canStart: () -> Boolean = { true }): Boolean {
        val visit = navigationRouter.activeEntry.value?.takeIf { it.id == sourceEntryId && it.hostResumed }
        val admits = appAccess.captureCurrentGrant()
        if (galleryRequest != null || galleryOwnsInput) return false
        return if (visit != null && admits() && canStart()) {
            cameraEpoch++
            galleryRequest = GalleryScanRequest(navigationRouter, appAccess, visit, admits)
            cameraWork?.cancel()
            cameraWork = null
            true
        } else {
            false
        }
    }

    internal fun launchGallery(
        canStart: () -> Boolean,
        unavailable: () -> Unit,
        launch: () -> Unit
    ) {
        if (!beginGalleryRequest(canStart)) return
        val pending = galleryRequest
        launchImagePicker(launch) {
            if (galleryRequest === pending) {
                galleryRequest = null
                if (canStart()) unavailable()
            }
        }
    }

    internal fun takeGalleryRequest(): GalleryScanRequest? = galleryRequest?.also {
        galleryRequest = null
        decodingRequest = it
    }

    internal fun finishGalleryRequest(request: GalleryScanRequest?) {
        if (decodingRequest === request) decodingRequest = null
    }
}

internal fun launchImagePicker(launch: () -> Unit, unavailable: () -> Unit) {
    try {
        launch()
    } catch (_: android.content.ActivityNotFoundException) {
        unavailable()
    } catch (_: SecurityException) {
        unavailable()
    }
}

/** Allows the picker to pause the host and keeps its result with the same route and app grant. */
internal class GalleryScanRequest(
    private val navigationRouter: NavigationRouter,
    private val appAccess: AppAccessSession,
    private val visit: ActiveNavigationEntry,
    private val admits: () -> Boolean,
) {
    fun ownsVisit(): Boolean = admits() && navigationRouter.retainsVisit(visit)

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
