package co.electriccoin.zcash.ui.common

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** Own the tap until storage commits or declines it, including before recomposition. */
internal class PreferenceChoiceSave(
    private val scope: CoroutineScope,
    private val store: suspend (Boolean) -> Unit,
) {
    private val choice = MutableStateFlow<Boolean?>(null)
    val pending = choice.asStateFlow()
    private var job: Job? = null

    fun save(enabled: Boolean) {
        if (!choice.compareAndSet(null, enabled)) return
        job = scope.launch { store(enabled) }.also { saving ->
            saving.invokeOnCompletion { choice.value = null }
        }
    }

    fun cancel() {
        job?.cancel()
    }
}
