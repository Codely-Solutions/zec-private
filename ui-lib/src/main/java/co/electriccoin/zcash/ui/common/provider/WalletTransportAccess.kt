package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keeps an admitted native submission and its endpoint workers alive until Reset can safely erase. */
class WalletTransportAccess(
    private val resetProgress: ResetProgressStore? = null,
    private val transportGate: WalletSdkTransportGate? = null,
    private val permitsEndpointChange: () -> Boolean = { true },
) {
    private val admission = Mutex()
    private val active = MutableStateFlow(0)

    internal suspend fun changeEndpointIfIdle(change: suspend () -> Boolean): Boolean =
        changeModeIfIdle { permitsEndpointChange() && change() }

    internal suspend fun changeModeIfIdle(change: suspend () -> Boolean): Boolean {
        if (!admission.tryLock()) return false
        return try {
            active.value == 0 && resetProgress?.isPending?.value != true && change()
        } finally {
            admission.unlock()
        }
    }

    internal suspend fun <T> whileOperating(block: suspend (Lease) -> T): T {
        val lease = admission.withLock {
            check(resetProgress?.isPending?.value != true) { "Wallet reset is pending" }
            transportGate?.requireAccess()
            retain()
        }
        return try {
            block(lease)
        } finally {
            lease.release()
        }
    }

    /** Stop waiting for an engine when Reset has closed admission. An entered SDK call still drains. */
    internal suspend fun <T : Any> awaitWalletEngine(lookup: suspend () -> T): T? {
        val pending = resetProgress?.isPending
        return if (pending == null) {
            lookup()
        } else {
            coroutineScope {
                val reset = async(start = CoroutineStart.UNDISPATCHED) { pending.first { it } }
                val engine = async { lookup() }
                try {
                    select<T?> {
                        reset.onAwait { null }
                        engine.onAwait { result -> result.takeUnless { pending.value } }
                    }
                } finally {
                    reset.cancel()
                    engine.cancel()
                }
            }
        }
    }

    internal suspend fun drainForReset() {
        check(resetProgress?.isPending?.value == true) { "Wallet reset must close transport admission" }
        val admitted = admission.withLock { active.value }
        if (admitted != 0) active.first { it == 0 }
    }

    private fun retain(): Lease {
        active.update { it + 1 }
        return Lease()
    }

    internal inner class Lease {
        fun retainUntilDrain(): () -> Unit {
            val completion = retain()
            return completion::release
        }

        fun release() {
            active.update { it - 1 }
        }
    }
}
