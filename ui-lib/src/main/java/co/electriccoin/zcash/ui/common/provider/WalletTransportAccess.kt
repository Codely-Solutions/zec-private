package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import kotlin.time.Duration.Companion.seconds

/** Keeps endpoint writes disjoint from admitted wallet operations and their broadcasts. */
class WalletTransportAccess(
    private val transportGate: WalletSdkTransportGate? = null,
    private val resetProgress: ResetProgressStore? = null,
) {
    private val endpointWrite = Mutex()
    private val activeOperations = MutableStateFlow(0)
    private val retired = MutableStateFlow<WeakReference<Synchronizer>?>(null)
    private val admissionOpen = MutableStateFlow(false)
    private val admissionClosed = combine(
        transportGate?.inputSuspension ?: admissionOpen, resetProgress?.isPending ?: admissionOpen,
    ) { suspended, resetPending -> suspended || resetPending }
    internal val authorityChanges = combine(retired, admissionClosed) { _, _ -> Unit }

    /** Defers when wallet transport is suspended, while keeping real cancellation visible. */
    suspend fun <T> withStableEndpoint(block: suspend () -> T): T? =
        try {
            whileOperating { block() }
        } catch (_: TransportSuspended) {
            null
        }


    internal suspend fun <T> whileOperating(block: suspend (Lease) -> T): T {
        val lease = endpointWrite.withLock {
            if (transportUnavailable) throw TransportSuspended()
            retain()
        }
        return try {
            block(lease)
        } finally {
            lease.release()
        }
    }

    internal suspend fun <T> ifIdleSwitch(block: suspend () -> T): T? {
        if (!endpointWrite.tryLock()) return null
        try {
            return if (!transportUnavailable && activeOperations.value == 0) block() else null
        } finally {
            endpointWrite.unlock()
        }
    }

    internal suspend fun switchWhenIdle(block: suspend () -> Unit) {
        while (!transportUnavailable) {
            activeOperations.first { it == 0 }
            endpointWrite.withLock {
                if (transportUnavailable) return
                if (activeOperations.value == 0) {
                    block()
                    return
                }
            }
        }
    }

    internal suspend fun drainForReset() {
        check(resetProgress?.isPending?.value == true) { "Wallet reset must close transport admission" }
        // Wait for any endpoint write or lease admission that passed before the pending marker.
        val admitted = endpointWrite.withLock { activeOperations.value }
        if (admitted != 0) activeOperations.first { it == 0 }
    }

    internal fun retire(synchronizer: Synchronizer?) {
        retired.value = synchronizer?.let(::WeakReference)
    }

    fun isRetired(synchronizer: Synchronizer): Boolean =
        transportUnavailable || retired.value?.get() === synchronizer

    internal fun awaitingEndpointReplacement(current: Synchronizer?): Boolean {
        val previous = retired.value ?: return false
        return current == null || current === previous.get()
    }

    internal suspend fun current(provider: SynchronizerProvider, waitForInitial: Boolean = true): Synchronizer? {
        if (transportUnavailable) return null
        val retirement = retired.value
        val old = retirement?.get()
        return when {
            old == null && waitForInitial -> admissionClosed.awaitEngine { provider.getSynchronizer() }
            old == null -> provider.synchronizer.value?.takeIf(provider::isCurrentEngine)
            else -> withTimeoutOrNull(8.seconds) {
                admissionClosed.awaitEngine {
                    provider.synchronizer.first { it != null && it !== old && provider.isCurrentEngine(it) }
                }
            }.also { if (it != null && !transportUnavailable) retired.compareAndSet(retirement, null) }
        }?.takeUnless { transportUnavailable }
    }

    internal class TransportSuspended : CancellationException("Wallet transport is temporarily unavailable")

    private val transportUnavailable
        get() = transportGate?.inputSuspended == true || resetProgress?.isPending?.value == true

    private fun retain(): Lease {
        activeOperations.update { it + 1 }
        return Lease()
    }

    internal inner class Lease {
        /** Call while the owning operation itself is still active. */
        fun retainUntilDrain(): () -> Unit {
            val completion = retain()
            return completion::release
        }

        fun release() {
            activeOperations.update { it - 1 }
        }
    }
}

/** Only engine lookup is interruptible on admission closure. Admitted SDK work still drains. */
private suspend fun Flow<Boolean>.awaitEngine(lookup: suspend () -> Synchronizer?): Synchronizer? = coroutineScope {
    val closed = async(start = CoroutineStart.UNDISPATCHED) { first { it } }
    val engine = async { lookup() }
    try {
        select {
            closed.onAwait { null }
            engine.onAwait { it }
        }
    } finally {
        closed.cancel()
        engine.cancel()
    }
}

/** Submission callers must distinguish refused admission from cancellation. */
internal suspend fun <T> WalletTransportAccess.whileSubmitting(block: suspend (WalletTransportAccess.Lease) -> T): T =
    try {
        whileOperating(block)
    } catch (_: WalletTransportAccess.TransportSuspended) {
        throw WalletTransportUnavailableBeforeSubmission()
    }

internal class WalletTransportUnavailableBeforeSubmission :
    IllegalStateException("Wallet transport is temporarily unavailable")
