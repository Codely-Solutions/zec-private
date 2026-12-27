package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.model.SwapAsset
import co.electriccoin.zcash.ui.common.model.resolveSelection
import co.electriccoin.zcash.ui.common.repository.SwapRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Let a picker finish before applying the default. Cancellation leaves the default available. */
internal class SwapPreselection(
    scope: CoroutineScope,
    initial: GetPreselectedSwapAssetUseCase,
    repository: SwapRepository,
    applyDefault: (SwapAsset) -> Unit,
) {
    private val picker = Mutex()
    private val pending = scope.launch {
        val asset = initial()
        picker.withLock {
            ensureActive()
            val catalog = repository.assets.value
            val current = catalog.data?.resolveSelection(asset)
                ?: asset.takeIf { catalog.data == null || catalog.isLoading }
            if (current != null) applyDefault(current)
        }
    }

    suspend fun <T : Any> pick(
        replacesDefault: (T) -> Boolean = { true },
        open: suspend () -> T?,
    ): T? {
        if (!picker.tryLock()) return null
        try {
            val result = open()
            if (result != null && replacesDefault(result)) pending.cancel()
            return result
        } finally {
            picker.unlock()
        }
    }
}
