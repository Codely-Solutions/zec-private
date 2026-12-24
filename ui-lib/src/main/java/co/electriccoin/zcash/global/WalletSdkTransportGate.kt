package co.electriccoin.zcash.global

import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.common.provider.WalletSdkRead
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Keeps SDK wallet admission tied to a verified Tor preference in the same read generation. */
class WalletSdkTransportGate {
    private val current = MutableStateFlow<WalletSdkTransportRead?>(null)
    private val withdrawal = MutableStateFlow<Withdrawal?>(null)
    private val withdrawn = MutableStateFlow<Withdrawal?>(null)
    private val delivery = Mutex()

    internal val readiness = current.asStateFlow()
    private val restart = MutableStateFlow(false)
    val restartRequired = restart.asStateFlow()

    @Volatile
    private var saving = false

    internal val available: Boolean get() = !saving && !restart.value

    internal fun requireAccess() {
        check(available) { "Wallet transport is changing" }
    }

    // A preference listener may run before the durable commit returns. Hold mode delivery
    // until the write finishes and withdraw the wallet before any new route is admitted.
    internal suspend fun saveMode(enabled: Boolean, store: suspend () -> Unit) = delivery.withLock {
        requireAccess()
        val previous = checkNotNull(current.value?.takeIf { it.verified })
        saving = true
        try {
            store()
            if ((previous.choice == true) != enabled) restart.value = true
        } finally {
            saving = false
        }
    }

    fun isVerified(generation: Long): Boolean =
        !restart.value && withdrawal.value == null &&
            current.value?.let { it.generation == generation && it.verified } == true

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun walletDecisions(
        wallets: Flow<WalletSdkRead>,
        generation: StateFlow<Long>,
        suppressed: StateFlow<Boolean>,
    ): Flow<WalletSdkRead> {
        val observed = suppressed.flatMapLatest { closed ->
            // Reset must withdraw the wallet even when its persisted inputs have never emitted.
            if (closed) flowOf(null) else wallets.map<WalletSdkRead, WalletSdkRead?> { it }.onStart { emit(null) }
        }.buffer(0)
        val admission = combine(current, restart) { read, blocked -> read to blocked }
        return combine(observed, generation, admission, withdrawal, suppressed) { read, _, _, _, _ ->
            WalletSdkRead(generation.value, read?.let { admittedWallet(it, generation, suppressed) }, read?.expectedTor)
        }
    }

    internal fun walletInput(
        decisions: Flow<WalletSdkRead>,
        generation: StateFlow<Long>,
        suppressed: StateFlow<Boolean>,
    ): Flow<PersistableWallet?> = decisions.transform { decision ->
        val pending = withdrawal.value
        val wallet = admittedWallet(decision, generation, suppressed)
        emit(wallet)
        if (wallet == null && pending != null) withdrawn.value = pending
    }

    private fun admittedWallet(
        read: WalletSdkRead,
        generation: StateFlow<Long>,
        suppressed: StateFlow<Boolean>,
    ): PersistableWallet? =
        read.wallet?.takeIf {
            !suppressed.value && read.generation == generation.value && isVerified(read.generation) &&
                (read.expectedTor == null || read.expectedTor == (current.value?.choice == true))
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    internal fun transportInput(
        observe: () -> Flow<Boolean?>,
        generation: StateFlow<Long>,
        suppressed: StateFlow<Boolean>,
    ): Flow<Boolean?> = flow {
        var sentInitialMode = false
        combine(generation, suppressed, ::Pair).flatMapLatest { (selected, closed) ->
            if (closed) {
                flowOf(Observation(selected, null))
            } else {
                flow { emitAll(observe()) }
                    .map<Boolean?, Observation> { Observation(selected, Result.success(it)) }
                    .catch { failure ->
                        if (failure !is Exception || failure is CancellationException) throw failure
                        emit(Observation(selected, Result.failure(failure)))
                    }
            }
        }.buffer(0).collect { read ->
            delivery.withLock {
                if (read.generation != generation.value || (read.setting == null) != suppressed.value) return@withLock
                if (restart.value) return@withLock
                val setting = read.setting
                if (setting == null) {
                    current.value = null
                    // Unblock the SDK's null-wallet teardown before the first valid preference.
                    if (!sentInitialMode) {
                        emit(true)
                        sentInitialMode = true
                    }
                } else if (setting.isFailure) {
                    current.value = WalletSdkTransportRead(read.generation, verified = false)
                } else {
                    val choice = setting.getOrThrow()
                    val verified = WalletSdkTransportRead(read.generation, verified = true, choice = choice)
                    sentInitialMode = when {
                        current.value == verified && sentInitialMode -> true
                        else -> deliver(verified, generation, suppressed) || sentInitialMode
                    }
                }
            }
        }
    }

    private suspend fun FlowCollector<Boolean?>.deliver(
        read: WalletSdkTransportRead,
        generation: StateFlow<Long>,
        suppressed: StateFlow<Boolean>,
    ): Boolean {
        // The SDK combines two inputs independently. Let its wallet collector see null before switching routes.
        val request = Withdrawal()
        withdrawal.value = request
        return try {
            combine(generation, suppressed, withdrawn) { latest, closed, seen ->
                closed || latest != read.generation || seen === request
            }.first { it }
            if (suppressed.value || generation.value != read.generation) {
                false
            } else {
                emit(read.choice)
                if (!suppressed.value && generation.value == read.generation) current.value = read
                true
            }
        } finally {
            withdrawal.value = null
        }
    }

    private class Withdrawal

    private data class Observation(val generation: Long, val setting: Result<Boolean?>?)
}

internal data class WalletSdkTransportRead(
    val generation: Long,
    val verified: Boolean,
    val choice: Boolean? = null,
)
