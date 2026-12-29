package co.electriccoin.zcash.ui.screen.redeemgift

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.design.util.LocalNavController
import co.electriccoin.zcash.ui.screen.scan.ImageToQrCodeResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject

@Composable
internal fun rememberGiftGallery(
    entry: NavBackStackEntry,
    visit: State<ScreenVisit?>,
    vm: GallerySession,
): GiftGallery {
    val navController = LocalNavController.current
    val appAccess = koinInject<AppAccessSession>()
    val scope = rememberCoroutineScope()
    val gallery = remember(entry, vm, navController, appAccess, scope, visit) {
        GiftGallery(
            entry.id,
            { navController.currentBackStackEntry?.id == entry.id },
            appAccess,
            scope,
            { visit.value },
            vm,
        )
    }
    DisposableEffect(gallery, navController) {
        val listener = NavController.OnDestinationChangedListener { controller, _, _ ->
            if (controller.currentBackStackEntry?.id != entry.id) gallery.invalidate()
        }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    LaunchedEffect(gallery, appAccess) {
        appAccess.grant.collect { gallery.invalidateRevokedRequest() }
    }
    return gallery
}

/** Holds picker authority in the entry's VM so Android can redeliver the result after recreation. */
internal class GallerySession(
    val onImageScanned: (ImageToQrCodeResult, GiftScreenOrigin, () -> Boolean) -> Job,
) {
    var galleryRequest by mutableStateOf<GiftGalleryRequest?>(null)
}

internal class GiftGalleryRequest(val entryId: String, val grant: AppAccessSession.Grant) {
    var isDelivering = false
}

internal class GiftGallery(
    private val entryId: String,
    private val isAtEntry: () -> Boolean,
    private val appAccess: AppAccessSession,
    private val scope: CoroutineScope,
    private val visit: () -> ScreenVisit?,
    private val vm: GallerySession,
) {
    private var cameraEpoch = 0

    private val request: GiftGalleryRequest?
        get() = vm.galleryRequest?.takeIf { it.entryId == entryId }

    val isPending: Boolean
        get() = request != null

    fun captureCameraDelivery(): () -> Boolean {
        val epoch = cameraEpoch
        return { cameraEpoch == epoch && !isPending }
    }

    fun begin(origin: GiftScreenOrigin): ((ImageToQrCodeResult?) -> Unit)? {
        invalidateRevokedRequest()
        val grant = appAccess.grant.value
        val validOrigin = origin.entryId == entryId && origin.permits()
        if (grant == null || vm.galleryRequest != null || !validOrigin) return null
        val opened = GiftGalleryRequest(entryId, grant)
        cameraEpoch++
        vm.galleryRequest = opened
        return { result -> receive(opened, result) }
    }

    fun captureRestoredHandler(): ((ImageToQrCodeResult?) -> Unit)? =
        request?.let { expected -> { result -> receive(expected, result) } }

    fun invalidate() {
        request?.let(::finish)
    }

    fun invalidateRevokedRequest() {
        if (request?.let { appAccess.permits(it.grant) } == false) invalidate()
    }

    private fun receive(expected: GiftGalleryRequest, result: ImageToQrCodeResult?) {
        if (request !== expected || expected.isDelivering) return
        if (result == null || !retains(expected)) {
            finish(expected)
        } else {
            expected.isDelivering = true
            scope.launch(start = CoroutineStart.UNDISPATCHED) { deliver(expected, result) }
        }
    }

    private fun retains(expected: GiftGalleryRequest): Boolean =
        request === expected && isAtEntry() && appAccess.permits(expected.grant)

    private fun finish(expected: GiftGalleryRequest) {
        if (request === expected) {
            cameraEpoch++
            vm.galleryRequest = null
        }
    }

    private suspend fun deliver(expected: GiftGalleryRequest, result: ImageToQrCodeResult) {
        try {
            val resumed = combine(snapshotFlow { request to visit() }, appAccess.grant) { (_, resumed), _ ->
                resumed to retains(expected)
            }.first { (resumed, owns) -> !owns || resumed?.isCurrent() == true }.first
            if (resumed != null && retains(expected)) {
                val origin = GiftScreenOrigin(entryId) { resumed.isCurrent() && retains(expected) }
                // Keep camera delivery suppressed until the decoded image has been handled.
                vm.onImageScanned(result, origin) { retains(expected) }.also(resumed::cancelOnEnd).join()
            }
        } finally {
            finish(expected)
        }
    }
}
