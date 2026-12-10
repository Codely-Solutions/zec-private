package co.electriccoin.zcash.ui

import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Retains only a scanner request while the wallet or its authentication screen owns the host. */
class ExternalPaymentScanRequest {
    private val pending = MutableStateFlow(false)
    private val delivery = Mutex()
    private var restored = false
    internal val changes = pending.asStateFlow()

    internal fun request() {
        pending.value = true
    }

    internal fun restore(saved: Boolean) {
        if (restored) return
        restored = true
        if (saved) request()
    }

    internal suspend fun present(
        canPresent: () -> Boolean,
        navigate: suspend (NavigationCommand, () -> Boolean) -> Boolean,
    ) = delivery.withLock {
        val allowed = { pending.value && canPresent() }
        if (allowed() && navigate(NavigationCommand.Forward(listOf(ThirdPartyScan)), allowed)) pending.value = false
    }
}
