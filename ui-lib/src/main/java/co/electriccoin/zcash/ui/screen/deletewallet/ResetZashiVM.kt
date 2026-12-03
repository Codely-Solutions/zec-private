package co.electriccoin.zcash.ui.screen.deletewallet

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.awaitForegroundAfterAuthentication
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.common.component.WalletConfirmation
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.component.ZashiConfirmationState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.isForegroundAtEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update

class ResetZashiVM(
    private val navigationRouter: NavigationRouter,
    private val resetZashi: ResetZashiUseCase,
    private val errorStateMapper: ErrorMapperUseCase,
    appAccess: AppAccessSession,
) : ViewModel() {
    private val isKeepFilesChecked = MutableStateFlow(true)
    private val confirmation = WalletConfirmation(appAccess)
    private val resetLce = mutableLce<Unit>()

    val state: StateFlow<LceState<ResetZashiState>> =
        combine(
            isKeepFilesChecked,
            confirmation.state,
            resetLce.state,
            resetZashi.isPending,
            resetZashi.isRunning,
        ) { isKeepFilesChecked, confirmationDialog, lce, pending, running ->
            createState(
                isKeepFilesChecked = isKeepFilesChecked,
                confirmationDialog = confirmationDialog,
                isLoading = lce.loading || running,
                isPending = pending,
            )
        }.withLce(resetLce) { error ->
            errorStateMapper.mapToState(
                error,
                message = stringRes(R.string.wallet_reset_failed),
                supportWithoutDiagnostics = resetZashi.isPending.value,
            )
        }.combine(resetZashi.failedAttempt) { state, failure ->
            val current = state.content
            when {
                current?.isPending != true -> state
                failure?.requiresRestart == true ->
                    state.copy(content = current.copy(requiresRestart = true), error = null)
                else -> state.copy(error = failure?.let(::pendingError))
            }
        }.stateIn(
            this,
            LceState(
                content = createState(
                    isKeepFilesChecked = isKeepFilesChecked.value,
                    confirmationDialog = null,
                    isLoading = resetZashi.isRunning.value,
                    isPending = resetZashi.isPending.value,
                )
            )
        )

    private fun pendingError(failure: ResetZashiUseCase.PendingResetFailure) = errorStateMapper.mapToState(
        error = LceContent.Error(
            cause = IllegalStateException("Pending wallet reset failed"),
            restart = {
                if (!resetZashi.isRunning.value && resetZashi.dismissFailure(failure)) onConfirmReset()
            },
            dismiss = { resetZashi.dismissFailure(failure) },
            isCurrent = { resetZashi.failedAttempt.value === failure && !resetZashi.isRunning.value },
        ),
        message = stringRes(R.string.wallet_reset_failed),
        supportWithoutDiagnostics = true,
    )

    private fun createState(
        isKeepFilesChecked: Boolean,
        confirmationDialog: ZashiConfirmationState?,
        isLoading: Boolean,
        isPending: Boolean,
    ) = ResetZashiState(
        onBack = { if (!resetZashi.isRunning.value && !resetZashi.isPending.value) navigationRouter.back() },
        checkboxState =
            CheckboxState(
                title = stringRes(R.string.deleteWallet_metadataWarn1),
                subtitle = if (isKeepFilesChecked) {
                    stringRes(R.string.deleteWallet_metadataRestore)
                } else {
                    stringRes(R.string.deleteWallet_metadataWarn2)
                },
                isChecked = isKeepFilesChecked,
                onClick = ::onCheckboxToggled
            ),
        buttonState =
            ButtonState(
                text = if (isPending) {
                    stringRes(R.string.wallet_initialization_retry)
                } else {
                    stringRes(co.electriccoin.zcash.ui.design.R.string.general_confirm)
                },
                isLoading = isLoading,
                onClick = { onConfirmClicked() }
            ),
        confirmationDialog = confirmationDialog,
        isPending = isPending,
    )

    private fun onCheckboxToggled() = isKeepFilesChecked.update { !it }

    internal fun bindSettings(
        state: ResetZashiState,
        sourceEntryId: String,
        access: AppAccessSession,
        grant: AppAccessSession.Grant?,
        foreground: Flow<Boolean>,
        isForeground: () -> Boolean,
    ): ResetZashiState {
        val hasOriginalGrant = { access.permits(grant) }
        return bindRecovery(
            state = state,
            canReview = {
                hasOriginalGrant() && isForeground() && navigationRouter.isForegroundAtEntry(sourceEntryId)
            },
            awaitHost = {
                navigationRouter.awaitForegroundAfterAuthentication(
                    sourceEntryId, foreground, access.grant.map { Unit }, hasOriginalGrant
                )
            },
            onBack = { navigationRouter.backFrom(sourceEntryId) },
        )
    }

    internal fun bindRecovery(
        state: ResetZashiState,
        canReview: () -> Boolean,
        awaitHost: suspend () -> Boolean,
        onBack: () -> Unit,
    ) = state.copy(
        onBack = { if (!resetZashi.isRunning.value && !resetZashi.isPending.value) onBack() },
        buttonState = state.buttonState.copy(onClick = { onConfirmClicked(canReview, awaitHost) }),
    )

    private fun onConfirmClicked(
        canReview: () -> Boolean = { true },
        awaitHost: suspend () -> Boolean = { true },
    ) {
        if (!canReview() || resetZashi.isRunning.value || resetZashi.failedAttempt.value?.requiresRestart == true) {
            return
        }
        if (resetZashi.isPending.value) {
            onConfirmReset()
            return
        }

        val keepFiles = isKeepFilesChecked.value
        confirmation.show(
            onConfirmed = { grant ->
                val permits = { grant() && canReview() }
                if (permits()) onConfirmReset(keepFiles, permits, awaitHost)
            },
        ) { confirm, dismiss ->
            ZashiConfirmationState.destructive(
                title = stringRes(R.string.deleteWallet_sheet_title),
                message = stringRes(R.string.deleteWallet_sheet_msg),
                primaryText = stringRes(R.string.deleteWallet_actionButtonTitle),
                secondaryText = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                onPrimary = confirm,
                onBack = dismiss,
            )
        }
    }

    private fun onConfirmReset(
        keepFiles: Boolean = isKeepFilesChecked.value,
        permits: () -> Boolean = { true },
        awaitHost: suspend () -> Boolean = { true },
    ) {
        resetLce.guardLoading {
            resetLce.execute {
                runCatchingRecoverable { resetZashi(keepFiles, permits, awaitHost) }.onFailure {
                    if (!resetZashi.isPending.value) throw it
                }
            }
        }
    }
}
