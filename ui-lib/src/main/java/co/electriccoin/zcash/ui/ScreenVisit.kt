package co.electriccoin.zcash.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.navigation.NavBackStackEntry
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A callback rendered on one resumed visit loses its authority when that visit ends. */
internal class ScreenVisit {
    private val current = AtomicBoolean(true)

    fun isCurrent() = current.get()

    fun end() = current.set(false)
}

@Composable
internal fun rememberScreenVisit(owner: LifecycleOwner): ScreenVisit? = rememberScreenVisitState(owner).value

@Composable
internal fun rememberScreenVisitState(owner: LifecycleOwner): State<ScreenVisit?> {
    val visit = remember(owner) { mutableStateOf<ScreenVisit?>(null) }
    LifecycleResumeEffect(owner, lifecycleOwner = owner) {
        val resumed = ScreenVisit()
        visit.value = resumed
        onPauseOrDispose {
            resumed.end()
            visit.value = null
        }
    }
    return visit
}

fun NavigationRouter.navigateFromVisit(
    entryId: String,
    isCurrent: () -> Boolean,
    command: () -> NavigationCommand?,
) = custom(visitCommand(entryId, isCurrent, command))

/** Wait briefly for the serial navigator to finish closing the keyboard. Recheck ownership at delivery. */
fun NavigationRouter.queueFromVisit(
    scope: CoroutineScope,
    entryId: String,
    isCurrent: () -> Boolean,
    command: () -> NavigationCommand?,
) = scope.launch(start = CoroutineStart.UNDISPATCHED) {
    withTimeoutOrNull(PAYMENT_NAVIGATION_BUDGET) {
        // A camera must stay paused until the navigator resolves the exit, even after admission.
        val resolved = CompletableDeferred<Unit>()
        sendVisit(visitCommand(entryId, { isActive && isCurrent() }) {
            command().also { resolved.complete(Unit) }
        })
        resolved.await()
    }
}

private fun visitCommand(
    entryId: String,
    isCurrent: () -> Boolean,
    command: () -> NavigationCommand?,
): (NavBackStackEntry?) -> NavigationCommand? = { current ->
    if (current?.id != entryId || !isCurrent()) {
        null
    } else {
        NavigationCommand.FromEntry { active ->
            if (active?.id == entryId && isCurrent()) command() else null
        }
    }
}

/** A refused or undelivered route leaves its payment draft available for a fresh action. */
suspend fun NavigationRouter.deliverFromVisit(
    entryId: String,
    isCurrent: () -> Boolean,
    command: () -> NavigationCommand?,
): Boolean {
    val receipt = CompletableDeferred<Boolean>()
    navigateFromVisit(entryId, { receipt.isActive && isCurrent() }) {
        command().also { receipt.complete(it != null) }
    }
    return try {
        withTimeoutOrNull(PAYMENT_NAVIGATION_BUDGET) { receipt.await() } == true
    } finally {
        receipt.cancel()
    }
}

private val PAYMENT_NAVIGATION_BUDGET = 2.seconds
