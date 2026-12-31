package co.electriccoin.zcash.ui

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.reflect.KClass
import kotlin.time.Duration.Companion.seconds

class NavigationOrigin(val entryId: String, val isCurrent: () -> Boolean)

class NavigationOrigins {
    internal val enrollmentVisits = kotlinx.coroutines.flow.MutableStateFlow<NavigationOrigin?>(null)

    private val pending = mutableMapOf<Any, () -> Unit>()

    internal fun observe(controller: NavController): () -> Unit {
        val listener = NavController.OnDestinationChangedListener { current, _, _ ->
            pending.toMap().forEach { (route, removed) ->
                try {
                    current.getBackStackEntry(route)
                } catch (_: IllegalArgumentException) {
                    removed()
                }
            }
        }
        controller.addOnDestinationChangedListener(listener)
        return { controller.removeOnDestinationChangedListener(listener) }
    }

    internal fun track(route: Any, removed: () -> Unit) {
        pending[route] = removed
    }

    internal fun forget(route: Any) {
        pending.remove(route)
    }

    private var origin: ((KClass<*>?) -> NavigationOrigin?)? = null

    fun captureOrigin(target: KClass<*>) = origin?.invoke(target)

    fun captureVisit(entryId: String) = origin?.invoke(null)?.takeIf { it.entryId == entryId && it.isCurrent() }

    fun bindOrigin(provider: (KClass<*>?) -> NavigationOrigin?): () -> Unit {
        origin = provider
        return { if (origin === provider) origin = null }
    }
}

interface NavigationRouter {
    val origins: NavigationOrigins? get() = null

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

    suspend fun sendVisit(block: (NavBackStackEntry?) -> NavigationCommand?) = custom(block)

    /**
     * Pop all screens from backstack except for the root.
     */
    fun backToRoot()

    fun observePipeline(): Flow<BaseNavigationCommand>
}

class NavigationRouterImpl : NavigationRouter {
    override val origins = NavigationOrigins()

    private val pipeline = NavigationPipeline()

    override fun forward(vararg routes: Any) = pipeline.offer(NavigationCommand.Forward(routes.toList()))

    override fun replace(vararg routes: Any) = pipeline.offer(NavigationCommand.Replace(routes.toList()))

    override fun replaceAll(vararg routes: Any) = pipeline.offer(NavigationCommand.ReplaceAll(routes.toList()))

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) =
        pipeline.offer(NavigationCommand.ReplaceFrom(route, routes.toList()))

    override fun back() = pipeline.offer(NavigationCommand.Back)

    override fun backTo(route: KClass<*>) = pipeline.offer(NavigationCommand.BackTo(route))

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) =
        pipeline.offer(CustomNavigationCommand(block))

    override suspend fun sendVisit(block: (NavBackStackEntry?) -> NavigationCommand?) {
        pipeline.sendVisit(block)
    }

    override fun backToRoot() = pipeline.offer(NavigationCommand.BackToRoot)

    override fun observePipeline() = pipeline.observe()
}

internal class NavigationPipeline {
    private var job: Job? = null

    var lastNavCommand: BaseNavigationCommand? = null
        private set

    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private val channel = Channel<BaseNavigationCommand>()

    fun observe() = channel.receiveAsFlow()

    suspend fun sendVisit(block: (NavBackStackEntry?) -> NavigationCommand?) {
        channel.send(CustomNavigationCommand(block))
    }

    fun offer(command: BaseNavigationCommand) {
        // Background callers (including swap failures) must share Main's ordering with expiry.
        scope.launch {
            if (command == lastNavCommand) return@launch
            job = coroutineContext.job
            lastNavCommand = command
            channel.trySend(command)
            delay(.5.seconds)
            // Custom routes can capture a screen and its account. Only release our own command.
            if (job === coroutineContext.job) {
                lastNavCommand = null
                job = null
            }
        }
    }
}

sealed interface BaseNavigationCommand

data class CustomNavigationCommand(
    val block: (current: NavBackStackEntry?) -> NavigationCommand?
) : BaseNavigationCommand

sealed interface NavigationCommand : BaseNavigationCommand {
    class FromEntry internal constructor(
        val resolve: (NavBackStackEntry?) -> NavigationCommand?,
    ) : NavigationCommand

    data class Forward(
        val routes: List<Any>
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
