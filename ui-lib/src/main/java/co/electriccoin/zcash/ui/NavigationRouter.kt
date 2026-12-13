package co.electriccoin.zcash.ui

import androidx.compose.runtime.snapshotFlow
import androidx.navigation.NavBackStackEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.job
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

interface NavigationRouter {
    val activeEntry: StateFlow<ActiveNavigationEntry?> get() = noActiveEntry

    fun registerEntryObserver(): ActiveNavigationEntryObserver = object : ActiveNavigationEntryObserver {
        override fun update(entry: ActiveNavigationEntry?) = Unit
        override fun close() = Unit
    }

    /**
     * Add [routes] to backstack.
     */
    fun forward(vararg routes: Any)

    /**
     * Replace current screen by the first route and add the rest of [routes] to backstack.
     */
    fun replace(vararg routes: Any)

    /**
     * Pop all screens except for the root and add [routes] to backstack.
     */
    fun replaceAll(vararg routes: Any)

    /**
     * Pop every screen back to and including the first [route] found on the backstack, then add [routes] to
     * backstack - the first of them takes the popped screen's place.
     */
    fun replaceFrom(route: KClass<*>, vararg routes: Any)

    /**
     * Pop last screen from backstack.
     */
    fun back()

    fun backTo(route: KClass<*>)

    fun custom(block: (NavBackStackEntry?) -> NavigationCommand?)

    /**
     * Pop all screens from backstack except for the root.
     */
    fun backToRoot()

    fun observePipeline(): Flow<BaseNavigationCommand>

    val pendingNavigation: PendingNavigation? get() = null
}

data class ActiveNavigationEntry(
    val id: String,
    val route: String?,
    val refundWarningRequestId: String? = null,
    val genericScanRequestId: String? = null,
    val contentEntryId: String? = id,
    val hostResumed: Boolean = true,
    val submissionProgressId: String? = null,
    /** A route returning to the top gets a new activation even if its entry ID is unchanged. */
    val routeActivation: Long = 0,
    /** Also advances when the host pauses or resumes. */
    val foregroundActivation: Long = 0,
    /** A continuous resumed host can carry a guarded handoff across its own destinations. */
    val hostActivation: Long = 0,
    val pickerRequestId: String? = null,
    val isFloatingWindow: Boolean = false,
)

internal fun NavigationRouter.bindReportHandoff(allowed: () -> Boolean): () -> Boolean {
    val owner = activeEntry.value?.takeIf { it.hostResumed }
    return { owner != null && isAtActivation(owner, continuousForeground = true) && allowed() }
}

interface ActiveNavigationEntryObserver {
    fun update(entry: ActiveNavigationEntry?)
    fun close()
    fun closeForConfigurationChange() = close()
}

private val noActiveEntry = MutableStateFlow<ActiveNavigationEntry?>(null).asStateFlow()

class PendingNavigation {
    private val pending = MutableStateFlow<Map<String, NavigationCommand.ForEntry>>(emptyMap())
    internal val commands = pending.asStateFlow()

    internal fun offer(command: NavigationCommand.ForEntry) {
        val before = pending.getAndUpdate { it + (command.sourceEntryId to command) }
        before[command.sourceEntryId]?.takeUnless { it == command }?.onDiscarded?.invoke()
    }

    internal fun discard(command: NavigationCommand.ForEntry) {
        if (remove(command)) command.onDiscarded?.invoke()
    }

    internal fun remove(command: NavigationCommand.ForEntry): Boolean {
        val before = pending.getAndUpdate { current ->
            if (current[command.sourceEntryId] === command) current - command.sourceEntryId else current
        }
        return before[command.sourceEntryId] === command
    }

    internal fun retainFor(sourceEntryId: String, contentEntryId: String) {
        val before = pending.getAndUpdate { current ->
            val command = current[sourceEntryId]
            when {
                command == null -> current
                !command.retainAfterSourceCloses || contentEntryId in current -> current - sourceEntryId
                else -> current - sourceEntryId + (contentEntryId to command.copy(sourceEntryId = contentEntryId))
            }
        }
        val original = before[sourceEntryId] ?: return
        if (!original.retainAfterSourceCloses || contentEntryId in before) original.onDiscarded?.invoke()
    }

    internal fun removeFor(sourceEntryId: String) {
        pending.getAndUpdate { it - sourceEntryId }[sourceEntryId]?.onDiscarded?.invoke()
    }
}

internal fun NavigationRouter.forwardFrom(
    sourceEntryId: String?,
    isStillAllowed: () -> Boolean,
    onDiscarded: (() -> Unit)? = null,
    buildRoute: () -> Any?,
) {
    if (isAtEntry(sourceEntryId)) {
        stageResultFrom(sourceEntryId, isStillAllowed, onDiscarded = onDiscarded) {
            buildRoute()?.let { NavigationCommand.Forward(listOf(it)) }
        }
    } else {
        onDiscarded?.invoke()
    }
}

/** Retains the result while another screen is covering its live owner. */
fun NavigationRouter.stageResultFrom(
    sourceEntryId: String?,
    isStillAllowed: () -> Boolean = { true },
    retainAfterSourceCloses: Boolean = false,
    deliveryReady: (() -> Boolean)? = null,
    onDiscarded: (() -> Unit)? = null,
    buildCommand: () -> NavigationCommand?,
) {
    if (!isStillAllowed()) {
        onDiscarded?.invoke()
        return
    }
    if (sourceEntryId == null) {
        if (deliveryReady?.invoke() != false) buildCommand()?.let { dispatchUnscoped(it) }
    } else {
        val command = NavigationCommand.ForEntry(
            sourceEntryId, isStillAllowed, buildCommand, retainAfterSourceCloses, acknowledge = {},
            deliveryReady = deliveryReady,
            onDiscarded = onDiscarded,
        )
        pendingNavigation?.offer(command) ?: custom { command.takeIf { deliveryReady?.invoke() != false } }
    }
}

fun NavigationRouter.discardResultFrom(sourceEntryId: String?, retainedContentEntryId: String? = null) {
    if (sourceEntryId != null) {
        if (retainedContentEntryId != null && retainedContentEntryId != sourceEntryId) {
            pendingNavigation?.retainFor(sourceEntryId, retainedContentEntryId)
        } else {
            pendingNavigation?.removeFor(sourceEntryId)
        }
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
internal suspend fun NavigationRouter.collectPendingForwards(navigator: Navigator, canCommit: () -> Boolean) {
    val queue = pendingNavigation ?: return
    combine(queue.commands, activeEntry) { commands, entry -> commands[entry?.id] }
        .flatMapLatest { command ->
            val ready = command?.deliveryReady
            if (ready == null) flowOf(command) else snapshotFlow { ready() }.filter { it }.map { command }
        }
        .filterNotNull()
        .collect { command ->
            if (canCommit() && queue.commands.value[command.sourceEntryId] === command) {
                val currentCommand = command.copy(
                    isStillAllowed = {
                        canCommit() && queue.commands.value[command.sourceEntryId] === command &&
                            command.isStillAllowed() && command.deliveryReady?.invoke() != false
                    },
                    buildCommand = {
                        if (queue.remove(command)) command.buildCommand() else null
                    },
                )
                navigator.executeCommand(currentCommand)
                if (!command.isStillAllowed()) queue.discard(command)
            }
        }
}

@Suppress("SpreadOperator") // Only the unscoped compatibility path adapts the existing vararg API.
private fun NavigationRouter.dispatchUnscoped(command: NavigationCommand): Unit = when (command) {
    is NavigationCommand.Forward -> forward(*command.routes.toTypedArray())
    is NavigationCommand.Replace -> replace(*command.routes.toTypedArray())
    is NavigationCommand.ReplaceAll -> replaceAll(*command.routes.toTypedArray())
    is NavigationCommand.ReplaceFrom -> replaceFrom(command.route, *command.routes.toTypedArray())
    is NavigationCommand.BackTo -> backTo(command.route)
    NavigationCommand.Back -> back()
    NavigationCommand.BackToRoot -> backToRoot()
    is NavigationCommand.ForEntry -> error("A scoped command requires its source entry")
}

/** Commits a command while the originating entry still owns navigation. */
suspend fun NavigationRouter.commitFrom(
    sourceEntryId: String?,
    isStillAllowed: () -> Boolean = { true },
    onCommitted: () -> Unit = {},
    buildCommand: () -> NavigationCommand?,
): Boolean = if (sourceEntryId == null) {
    val command = if (isStillAllowed()) buildCommand() else null
    command?.let {
        dispatchUnscoped(it)
        onCommitted()
    } != null
} else withTimeoutOrNull(2.seconds) {
    val waiter = currentCoroutineContext().job
    val receipt = CompletableDeferred<Boolean>()
    val command = CustomNavigationCommand { current ->
        val canCommit = { waiter.isActive && isStillAllowed() }
        if (current?.id == sourceEntryId && canCommit()) {
            NavigationCommand.ForEntry(sourceEntryId, canCommit, buildCommand) { committed ->
                if (committed) onCommitted()
                receipt.complete(committed)
            }
        } else {
            receipt.complete(false)
            null
        }
    }
    val router = this@commitFrom
    if (router is NavigationRouterImpl) router.submitOwned(command) else custom(command.block)
    receipt.await()
} == true

fun NavigationRouter.isAtEntry(sourceEntryId: String?) =
    sourceEntryId == null || activeEntry.value?.id == sourceEntryId

/** A user Back action may close only the entry that offered it. */
fun NavigationRouter.backFrom(sourceEntryId: String?) {
    when {
        sourceEntryId == null -> back()
        this is NavigationRouterImpl -> launchScopedBack(sourceEntryId)
        else -> custom {
            NavigationCommand.ForEntry(sourceEntryId, { true }, { NavigationCommand.Back }, acknowledge = {})
        }
    }
}

internal suspend fun <T> NavigationRouter.whileAtEntry(
    sourceEntryId: String?,
    requireForeground: Boolean = false,
    block: suspend () -> T,
): T? {
    if (sourceEntryId == null) return block()
    fun isOwner(entry: ActiveNavigationEntry?) =
        entry?.id == sourceEntryId && (!requireForeground || entry.hostResumed)
    return if (!isOwner(activeEntry.value)) null else coroutineScope {
        val operation = async { block() }
        val monitor = launch {
            activeEntry.first { !isOwner(it) }
            operation.cancel()
        }
        try {
            operation.await()
        } finally {
            monitor.cancel()
        }
    }
}

@Suppress("TooManyFunctions") // The router implements the individual navigation commands.
class NavigationRouterImpl : NavigationRouter {
    private var job: Job? = null

    private var lastNavCommand: BaseNavigationCommand? = null

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private val channel = Channel<BaseNavigationCommand>()
    private val entryState = MutableStateFlow<ActiveNavigationEntry?>(null)
    private val visitState = MutableStateFlow<ActiveNavigationEntry?>(null)
    private var entryObserver: ActiveNavigationEntryObserver? = null
    private var configurationEntry: ActiveNavigationEntry? = null
    private var routeActivation = 0L
    private var foregroundActivation = 0L
    private var hostActivation = 0L

    override val activeEntry = entryState.asStateFlow()
    internal val retainedVisit = visitState.asStateFlow()
    override val pendingNavigation = PendingNavigation()

    override fun registerEntryObserver(): ActiveNavigationEntryObserver =
        object : ActiveNavigationEntryObserver {
            override fun update(entry: ActiveNavigationEntry?) {
                if (entryObserver === this) publishActiveEntry(entry)
            }

            override fun close() {
                if (entryObserver === this) {
                    entryObserver = null
                    configurationEntry = null
                    publishActiveEntry(null)
                }
            }

            override fun closeForConfigurationChange() {
                if (entryObserver === this) {
                    configurationEntry = entryState.value ?: configurationEntry
                    entryObserver = null
                    publishActiveEntry(null)
                }
            }
        }.also {
            entryObserver = it
            publishActiveEntry(null)
        }

    private fun publishActiveEntry(entry: ActiveNavigationEntry?) {
        val previous = entryState.value
        if (previous?.hostResumed != entry?.hostResumed) hostActivation += 1
        if (previous?.id != entry?.id || previous?.hostResumed != entry?.hostResumed) foregroundActivation += 1
        val current = entry?.let {
            val sameVisit = (previous ?: configurationEntry)?.takeIf { old -> old.id == it.id }
            configurationEntry = null
            it.copy(
                routeActivation = sameVisit?.routeActivation ?: ++routeActivation,
                foregroundActivation = foregroundActivation,
                hostActivation = hostActivation,
            )
        }
        visitState.value = current ?: configurationEntry
        entryState.value = current
    }

    override fun forward(vararg routes: Any) = navigateWithBackoff(NavigationCommand.Forward(routes.toList()))

    override fun replace(vararg routes: Any) = navigateWithBackoff(NavigationCommand.Replace(routes.toList()))

    override fun replaceAll(vararg routes: Any) = navigateWithBackoff(NavigationCommand.ReplaceAll(routes.toList()))

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) =
        navigateWithBackoff(NavigationCommand.ReplaceFrom(route, routes.toList()))

    override fun back() = navigateWithBackoff(NavigationCommand.Back)

    override fun backTo(route: KClass<*>) = navigateWithBackoff(NavigationCommand.BackTo(route))

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) =
        navigateWithBackoff(CustomNavigationCommand(block))

    override fun backToRoot() = navigateWithBackoff(NavigationCommand.BackToRoot)

    override fun observePipeline() = channel.receiveAsFlow()

    // commitFrom bounds the wait and revokes the command if its caller leaves.
    internal suspend fun submitOwned(command: CustomNavigationCommand) = channel.send(command)

    internal fun launchScopedBack(sourceEntryId: String) {
        scope.launch { commitFrom(sourceEntryId) { NavigationCommand.Back } }
    }

    private fun navigateWithBackoff(command: BaseNavigationCommand) {
        if (job?.isActive == true && command == lastNavCommand) {
            return // skip if already running
        }
        lastNavCommand = command
        job =
            scope.launch {
                channel.trySend(command)
                delay(.5.seconds) // backoff
            }
    }
}

sealed interface BaseNavigationCommand

data class CustomNavigationCommand(
    val block: (current: NavBackStackEntry?) -> NavigationCommand?
) : BaseNavigationCommand

sealed interface NavigationCommand : BaseNavigationCommand {
    data class ForEntry(
        val sourceEntryId: String,
        val isStillAllowed: () -> Boolean,
        val buildCommand: () -> NavigationCommand?,
        val retainAfterSourceCloses: Boolean = false,
        // Snapshot state can temporarily prevent delivery without invalidating the result.
        val deliveryReady: (() -> Boolean)? = null,
        val onDiscarded: (() -> Unit)? = null,
        val acknowledge: (Boolean) -> Unit,
    ) : NavigationCommand

    data class Forward(
        val routes: List<Any>,
    ) : NavigationCommand

    data class Replace(
        val routes: List<Any>
    ) : NavigationCommand

    data class ReplaceAll(
        val routes: List<Any>
    ) : NavigationCommand

    data class ReplaceFrom(
        val route: KClass<*>,
        val routes: List<Any>
    ) : NavigationCommand

    data object Back : NavigationCommand

    data class BackTo(
        val route: KClass<*>
    ) : NavigationCommand

    data object BackToRoot : NavigationCommand
}
