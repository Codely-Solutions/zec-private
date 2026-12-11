package co.electriccoin.zcash.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.util.concurrent.atomic.AtomicBoolean

/** A callback rendered on one resumed visit loses its authority when that visit ends. */
internal class ScreenVisit {
    private val current = AtomicBoolean(true)

    fun isCurrent() = current.get()

    fun end() = current.set(false)
}

@Composable
internal fun rememberScreenVisit(owner: LifecycleOwner): ScreenVisit? {
    var visit by remember(owner) { mutableStateOf<ScreenVisit?>(null) }
    LifecycleResumeEffect(owner, lifecycleOwner = owner) {
        val resumed = ScreenVisit()
        visit = resumed
        onPauseOrDispose {
            resumed.end()
            visit = null
        }
    }
    return visit
}

internal fun NavigationRouter.navigateFromVisit(
    entryId: String,
    isCurrent: () -> Boolean,
    command: () -> NavigationCommand,
) = custom { current ->
    if (current?.id != entryId || !isCurrent()) {
        null
    } else {
        NavigationCommand.FromEntry { active ->
            if (active?.id == entryId && isCurrent()) command() else null
        }
    }
}
