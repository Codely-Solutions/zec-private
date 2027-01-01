package co.electriccoin.zcash.ui.common.model

import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

data class LceState<out T>(
    val content: T?,
    val isLoading: Boolean = content == null,
    val error: LceError? = null,
)

sealed interface LceError {
    class BottomSheet internal constructor(
        private val share: suspend (() -> Boolean) -> Boolean,
        build: (() -> Unit, () -> Unit) -> ZashiConfirmationState,
    ) : LceError {
        constructor(state: ZashiConfirmationState) : this({ false }, { _, _ -> state })

        private var scope: CoroutineScope? = null
        private var report: Job? = null
        val state: ZashiConfirmationState = build(::contactSupport) { report?.cancel() }

        internal fun resume(owner: CoroutineScope) {
            scope = owner
        }

        internal fun pause() {
            scope = null
            report?.cancel()
        }

        private fun contactSupport() {
            val owner = scope ?: return
            if (report?.isActive == true) return
            report = owner.launch {
                val current = { scope === owner && coroutineContext[Job]?.isActive == true }
                if (runCatchingRecoverable { share(current) }.getOrDefault(false) && current()) state.onBack()
            }
        }
    }
}

interface LceSource {
    val loading: Flow<Boolean>
    val error: Flow<LceContent.Error?>
}

fun groupLce(vararg lces: MutableLce<*>) =
    object : LceSource {
        override val loading: Flow<Boolean> =
            combine(lces.map { it.state }) { states ->
                states.any { it.loading }
            }

        override val error: Flow<LceContent.Error?> =
            combine(lces.map { it.state }) { states ->
                states.firstNotNullOfOrNull { it.error }
            }.distinctUntilChanged()
    }

/** A screen with no initial content must leave when its load error is dismissed. */
fun LceContent.Error.exitOnLoadFailure(load: MutableLce<*>, exit: () -> Unit): LceContent.Error =
    if (load.state.value.error !== this) {
        this
    } else {
        copy(dismiss = {
            if (load.state.value.error === this) {
                dismiss()
                exit()
            }
        })
    }
