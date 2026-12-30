package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TrackedSwap
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class UpdateSwapActivityMetadataUseCase(
    private val accounts: AccountDataSource,
    private val metadata: MetadataRepository,
    private val getSwapStatus: GetSwapStatusUseCase,
    private val wallet: WalletWriteAccess,
) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val polling = SwapActivityPolling(scope)

    init {
        accounts.selectedAccount.map { it?.sdkAccount?.accountUuid }
            .distinctUntilChanged()
            .onEach { polling.retireOthers(::selectedId) }
            .launchIn(scope)
    }

    private fun selectedId() = accounts.allAccounts.value?.singleOrNull { it.isSelected }?.sdkAccount?.accountUuid

    suspend operator fun invoke(activity: ActivityData) {
        val swap = when (activity) {
            is ActivityData.BySwap -> activity.swap
            is ActivityData.ByTransaction -> activity.metadata.swapMetadata
        }
        if (swap == null || !swap.needsBackgroundRefresh) return
        val version = wallet.token()
        val id = selectedId() ?: return
        val revision = accounts.selectionRevision
        val deposit = swap.depositAddress
        val current = { wallet.permits(version) && accounts.selectionRevision == revision && selectedId() == id }
        polling.start(id, revision, deposit, current) {
            refreshVisibleSwap(id, current, { metadata.trackedSwap(deposit) }, getSwapStatus::refresh)
        }
    }
}

// A visible row survives an engine retry. A missing engine cannot authorize a lookup,
// but the same wallet and selection can try to confirm the deposit again on the next tick.
internal suspend fun refreshVisibleSwap(
    account: AccountUuid,
    current: () -> Boolean,
    resolve: suspend () -> TrackedSwap?,
    refresh: suspend (TrackedSwap) -> SwapQuoteStatusData,
): Boolean {
    val tracked = withTimeoutOrNull(OWNER_LOOKUP_TIMEOUT) { resolve() }
    return when {
        !current() -> false
        tracked == null -> true
        tracked.account.sdkAccount.accountUuid != account || !tracked.saved.needsBackgroundRefresh -> false
        !tracked.current() -> true
        else -> {
            val report = refresh(tracked)
            current() && (!tracked.current() || report.status?.status?.isTerminal != true)
        }
    }
}

private val OWNER_LOOKUP_TIMEOUT = 15.seconds

internal class SwapActivityPolling(private val scope: CoroutineScope) {
    private data class Key(val account: AccountUuid, val revision: Long, val deposit: String)
    private class Watch(val job: Job, var observers: Int = 0)
    private val jobs = mutableMapOf<Key, Watch>()
    private val requests = Mutex()

    fun retireOthers(selected: () -> AccountUuid?) {
        // An earlier account emission can arrive after the new screen has already started polling.
        val stale = synchronized(jobs) {
            val current = selected()
            jobs.filterKeys { it.account != current }.values.map { it.job }
        }
        stale.forEach { it.cancel() }
    }

    suspend fun start(
        account: AccountUuid,
        revision: Long,
        deposit: String,
        current: () -> Boolean = { true },
        poll: suspend () -> Boolean,
    ) {
        val key = Key(account, revision, deposit)
        val watch = synchronized(jobs) {
            val running = jobs[key]?.takeUnless { it.job.isCompleted || it.job.isCancelled }
            val shared = running ?: Watch(
                scope.launch(start = CoroutineStart.LAZY) {
                    repeatUntilSettled { current() && poll() }
                }
            ).also { jobs[key] = it }
            shared.observers++
            shared
        }
        try {
            watch.job.join()
        } finally {
            val last = synchronized(jobs) {
                watch.observers--
                watch.observers == 0 && jobs.remove(key, watch)
            }
            if (last) watch.job.cancel()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun repeatUntilSettled(poll: suspend () -> Boolean) {
        while (true) {
            val pending = requests.withLock {
                currentCoroutineContext().ensureActive()
                try {
                    poll()
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    true
                } catch (_: Exception) {
                    true
                } finally {
                    // A disappearing row cancels its request, never the spacing shared by queued rows.
                    withContext(NonCancellable) { delay(1.seconds) }
                }
            }
            if (!pending) return
            delay(RETRY_DELAY)
        }
    }

    private companion object {
        val RETRY_DELAY = 15.seconds
    }
}
