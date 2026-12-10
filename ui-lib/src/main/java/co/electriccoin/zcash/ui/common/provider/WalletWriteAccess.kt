package co.electriccoin.zcash.ui.common.provider

import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Serializes wallet-owned writes with reset and invalidates work from an earlier wallet session. */
@Suppress("TooManyFunctions")
class WalletWriteAccess(private val progressStore: ResetProgressStore? = null) {
    private val mutex = Mutex()
    private val sdkRecovery = Mutex()
    private val setup = Mutex()
    private val depositNotification = Mutex()
    private val generation = MutableStateFlow(0L)
    private val setupGeneration = MutableStateFlow(0L)
    private val completedResets = MutableStateFlow(0L)
    private val setupPublication = MutableStateFlow(false)
    private val onboardingCommit = MutableStateFlow(false)
    val version = generation.asStateFlow()
    internal val setupVersion = setupGeneration.asStateFlow()
    internal val resetCompletions = completedResets.asStateFlow()
    internal val setupPublicationPending = setupPublication.asStateFlow()
    internal val onboardingCommitPending = onboardingCommit.asStateFlow()
    internal val admissionChanges = combine(generation, progressStore?.isPending ?: flowOf(false)) { _, _ -> Unit }
    @Volatile private var blocked = false
    @Volatile private var resetting = false
    private val isResetInactive get() = !resetting && progressStore?.isPending?.value != true

    internal val setupAdmissionVersion: Long?
        get() = setupVersion.value.takeIf { isResetInactive }

    fun token(): Long = generation.value

    fun permits(token: Long): Boolean =
        !blocked && isResetInactive && generation.value == token

    suspend fun <T> write(token: Long, block: suspend () -> T): T? = mutex.withLock {
        if (permits(token)) block() else null
    }

    internal suspend fun <T> withSdkRecovery(token: Long, block: suspend () -> T): T? = sdkRecovery.withLock {
        if (permits(token)) block() else null
    }

    /** Drain an admitted provider call before erasing or replacing the wallet that authorized it. */
    internal suspend fun withDepositNotification(token: Long, send: suspend () -> Unit): Boolean =
        depositNotification.withLock {
            if (!permits(token)) return@withLock false
            withContext(NonCancellable) { send() }
            true
        }

    /** The recovery screen may retry an encrypted read before the next wallet opens write admission. */
    internal suspend fun <T> withWalletReadRetry(token: Long, block: suspend () -> T): T? = sdkRecovery.withLock {
        if (isResetInactive && generation.value == token) block() else null
    }

    internal suspend fun <T> withWalletSetup(version: Long, block: suspend () -> T): T? = setup.withLock {
        if (setupAdmissionVersion == version) block() else null
    }

    internal suspend fun <T> commitOnboarding(write: suspend () -> T): T {
        onboardingCommit.value = true
        // A failed preference write can still update the memory cache. Reopen only on acknowledgment.
        val result = write()
        onboardingCommit.value = false
        return result
    }

    /** Closes admission before draining setup, SDK recovery, notifications and writes in acquisition order. */
    suspend fun beginReset() {
        resetting = true
        blocked = true
        setupGeneration.update { it + 1 }
        setup.withLock {
            sdkRecovery.withLock {
                depositNotification.withLock {
                    mutex.withLock {
                        blocked = true
                        generation.value += 1
                    }
                }
            }
        }
    }

    suspend fun finishReset() = mutex.withLock {
        if (resetting) {
            resetting = false
            completedResets.value += 1
        }
    }

    /** An explicit setup opens write admission. A verified identical recommit keeps the existing generation. */
    suspend fun replaceWallet(advanceGeneration: Boolean = true, block: suspend () -> Unit) = sdkRecovery.withLock {
        depositNotification.withLock {
            mutex.withLock {
                check(!resetting && progressStore?.isPending?.value != true) { "Wallet reset is pending" }
                // Admission observes the completed generation before receiving the new SDK wallet.
                if (advanceGeneration) setupPublication.value = true
                try {
                    block()
                    blocked = false
                    if (advanceGeneration) generation.value += 1
                } finally {
                    if (advanceGeneration) setupPublication.value = false
                }
            }
        }
    }
}
