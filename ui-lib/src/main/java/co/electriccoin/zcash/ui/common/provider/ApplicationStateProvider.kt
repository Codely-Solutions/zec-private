package co.electriccoin.zcash.ui.common.provider

import androidx.lifecycle.Lifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map

interface ApplicationStateProvider {
    val isInForeground: Flow<Boolean>

    fun onApplicationLifecycleChanged(event: Lifecycle.Event)

    fun observeOnForeground(): Flow<Unit>
}

class ApplicationStateProviderImpl : ApplicationStateProvider {
    // Workers start without an Activity. Opening a link cannot establish or extend foreground ownership.
    private val foreground = MutableStateFlow(false)
    override val isInForeground = foreground.asStateFlow()

    override fun onApplicationLifecycleChanged(event: Lifecycle.Event) {
        when (event) {
            Lifecycle.Event.ON_START -> foreground.value = true
            Lifecycle.Event.ON_STOP -> foreground.value = false
            else -> Unit
        }
    }

    override fun observeOnForeground(): Flow<Unit> = foreground.drop(1).filter { it }.map { Unit }
}
