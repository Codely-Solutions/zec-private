package co.electriccoin.zcash.ui.screen.viewingkey.remove

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import co.electriccoin.zcash.ui.common.usecase.GetViewOnlyAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.RemoveViewOnlyAccountUseCase
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.error.showFrom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

/**
 * Confirms removing the view-only account [RemoveVKAccountArgs.accountKeyId] names. Remove
 * Account authenticates the user and removes the account once, however often it is tapped; the
 * sheet stays up and ignores back until the removal ends. Success hides the sheet and only then
 * returns to the account list, past the edit screen of an account that no longer exists. A
 * dismissed or failed authentication leaves the sheet as it was; any other failure shows the error
 * screen over it. An id that names no view-only account goes straight back. The flow is only
 * reached from the account list, which the landing's `backTo(AccountListArgs::class)` requires on
 * the back stack; without it that call does nothing.
 */
internal class RemoveVKAccountVM(
    args: RemoveVKAccountArgs,
    private val getViewOnlyAccount: GetViewOnlyAccountUseCase,
    private val removeViewOnlyAccount: RemoveViewOnlyAccountUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val navigationRouter: NavigationRouter,
    private val sourceEntryId: String?,
) : ViewModel() {
    private val accountKeyId = args.accountKeyId

    private val isRemoving = MutableStateFlow(false)

    private val isHidden = MutableStateFlow(false)

    private var removeJob: Job? = null
    private var dismissed = false
    private val accountPresent = getViewOnlyAccount.observePresence(accountKeyId)
        .onEach { present ->
            if (present == false && !dismissed && removeJob?.isActive != true) {
                isHidden.value = true
                navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.Back }
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val state: StateFlow<RemoveVKAccountState?> =
        combine(isRemoving, isHidden, accountPresent) { isRemoving, isHidden, present ->
            if (isHidden) {
                null
            } else {
                RemoveVKAccountState.create(
                    isRemoving = isRemoving,
                    accountReady = present == true,
                    onRemoveClick = ::onRemoveClick,
                    onCancelClick = ::onBack,
                    onBack = ::onBack,
                )
            }
        }.stateIn(this)

    private fun onRemoveClick() {
        val canRemove = accountPresent.value == true && getViewOnlyAccount.current(accountKeyId) != null
        if (dismissed || removeJob?.isActive == true || !canRemove) return
        val entry = sourceEntryId?.let {
            navigationRouter.activeEntry.value?.takeIf { current -> current.id == it && current.hostResumed } ?: return
        }
        val ownsEntry = {
            entry == null || navigationRouter.activeEntry.value?.let {
                it.id == entry.id && it.routeActivation == entry.routeActivation
            } == true
        }
        removeJob = viewModelScope.launch { removeAndClose(ownsEntry) }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun removeAndClose(ownsEntry: () -> Boolean) {
        isRemoving.update { true }
        val removed = try {
            removeViewOnlyAccount(accountKeyId, ownsEntry)
        } catch (e: CancellationException) {
            throw e
        } catch (_: BiometricsCancelledException) {
            false
        } catch (_: BiometricsFailureException) {
            false
        } catch (e: Exception) {
            navigateToError.showFrom(sourceEntryId, ErrorArgs.General(e), isStillAllowed = ownsEntry)
            false
        }
        if (removed) {
            isHidden.update { true }
            delay(350.milliseconds)
            navigationRouter.stageResultFrom(sourceEntryId) { NavigationCommand.BackTo(AccountListArgs::class) }
        } else {
            isRemoving.update { false }
        }
    }

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    /**
     * Ignored while the account is being removed or the sheet is already on its way out, so back
     * can neither interrupt a deletion halfway nor pop a second screen after the removal.
     */
    private fun onBack() {
        if (removeJob?.isActive == true) return
        dismissed = true
        navigationRouter.backFrom(sourceEntryId)
    }
}
