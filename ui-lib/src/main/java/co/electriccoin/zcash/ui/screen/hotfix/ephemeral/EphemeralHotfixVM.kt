package co.electriccoin.zcash.ui.screen.hotfix.ephemeral

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import co.electriccoin.zcash.ui.common.usecase.FixEphemeralAddressUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import co.electriccoin.zcash.ui.ScreenVisit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class EphemeralHotfixVM(
    args: EphemeralHotfixArgs,
    isTorEnabledStorageProvider: IsTorEnabledStorageProvider,
    private val navigationRouter: NavigationRouter,
    private val fixEphemeralAddressUseCase: FixEphemeralAddressUseCase,
) : ViewModel() {
    private val text = MutableStateFlow(args.address)

    internal var visit: ScreenVisit? = null
    private val loading = MutableStateFlow(false)
    private val feedback = MutableStateFlow<String?>(null)
    private var request: Job? = null

    val state: StateFlow<EphemeralHotfixState?> =
        combine(
            text,
            loading,
            feedback,
            isTorEnabledStorageProvider.observe()
        ) { text, isLoading, result, isTorEnabled ->
            EphemeralHotfixState(
                address =
                    TextFieldState(
                        value = stringRes(text.orEmpty()),
                        onValueChange = { new ->
                            if (!loading.value) {
                                this.text.value = new
                                feedback.value = null
                            }
                        },
                        isEnabled = !isLoading && isTorEnabled == true,
                    ),
                button =
                    ButtonState(
                        stringRes(if (isLoading) "Checking…" else "Check for funds"),
                        onClick = ::onRecoverFundsClick,
                        isEnabled = !text.isNullOrBlank() && !isLoading && isTorEnabled == true
                    ),
                info =
                    stringRes(
                        "This operation requires Tor Protection. " +
                            "Please enable it in the Advanced Settings."
                    ).takeIf { isTorEnabled != true } ?: result?.let { stringRes(it) },
                onBack = ::onBack,
                title = stringRes("Discover Funds"),
                message =
                    stringRes(
                        "Check a transparent address for funds using Tor. Keep this screen open during the check."
                    ),
                subtitle = stringRes("Transparent Address"),
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue = null
        )

    internal fun leave() {
        visit = null
        request?.cancel()
        feedback.value = null
    }

    private fun onBack() {
        if (visit?.isCurrent() != true) return
        leave()
        navigationRouter.back()
    }

    @Suppress("TooGenericExceptionCaught")
    private fun onRecoverFundsClick() {
        val owner = visit?.takeIf { it.isCurrent() } ?: return
        val address = text.value.orEmpty().trim()
        if (address.isEmpty() || !loading.compareAndSet(false, true)) return
        feedback.value = null
        request = viewModelScope.launch {
            try {
                val found = fixEphemeralAddressUseCase(address, owner::isCurrent)
                if (owner.isCurrent()) {
                    feedback.value = if (found) "Funds discovered." else "No funds confirmed. Check the address."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (owner.isCurrent()) {
                    feedback.value = "Could not check this address. Check the address and Tor connection."
                }
            } finally {
                loading.value = false
            }
        }
    }
}
