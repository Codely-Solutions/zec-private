package co.electriccoin.zcash.ui.common.component

import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

class WalletConfirmation(private val appAccess: AppAccessSession) {
    private val pending = MutableStateFlow<Confirmation?>(null)
    val state = combine(pending, appAccess.grantChanges()) { current, _ ->
        current?.takeIf { it.permits() }?.state
    }

    fun show(
        onConfirmed: (permits: () -> Boolean) -> Unit,
        create: (confirm: () -> Unit, dismiss: () -> Unit) -> ZashiConfirmationState,
    ) {
        val permits = appAccess.captureCurrentGrant()
        if (!permits()) return
        lateinit var current: Confirmation
        val state = create(
            { if (pending.compareAndSet(current, null) && permits()) onConfirmed(permits) },
            { pending.compareAndSet(current, null) },
        )
        current = Confirmation(state, permits)
        pending.value = current
    }

    private class Confirmation(val state: ZashiConfirmationState, val permits: () -> Boolean)
}
