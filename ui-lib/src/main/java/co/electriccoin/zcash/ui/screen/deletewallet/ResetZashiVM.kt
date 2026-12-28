package co.electriccoin.zcash.ui.screen.deletewallet

import androidx.lifecycle.ViewModel
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update

class ResetZashiVM(
    private val navigationRouter: NavigationRouter,
    private val resetZashi: ResetZashiUseCase,
    private val errorStateMapper: ErrorMapperUseCase,
    private val appAccess: AppAccessSession,
) : ViewModel() {
    private val isKeepFilesChecked = MutableStateFlow(true)
    private val confirmationDialogFlow = MutableStateFlow<ZashiConfirmationState?>(null)
    private val resetLce = mutableLce<Unit>()
    internal val pendingFailure = resetZashi.failedAttempt

    val state: StateFlow<LceState<ResetZashiState>> =
        combine(
            isKeepFilesChecked,
            confirmationDialogFlow,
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
                recoveryAccess = currentRecoveryGrant(),
            )
        }.combine(pendingFailure) { state, failure ->
            val current = state.content
            when {
                current?.isPending != true -> state
                failure?.requiresRestart == true ->
                    state.copy(content = current.copy(requiresRestart = true), error = null)
                else -> state.copy(error = null)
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

    private fun currentRecoveryGrant(): () -> Boolean {
        val grant = appAccess.grant.value
        return { appAccess.permits(grant) }
    }

    internal fun pendingError(
        failure: ResetZashiUseCase.PendingResetFailure,
        canReview: () -> Boolean,
        awaitHost: suspend () -> Boolean,
    ) = errorStateMapper.mapToState(
        error = LceContent.Error(
            cause = IllegalStateException("Pending wallet reset failed"),
            restart = {
                if (canReview() && !resetZashi.isRunning.value && resetZashi.dismissFailure(failure)) {
                    onConfirmReset(canReview, awaitHost)
                }
            },
            dismiss = { if (canReview()) resetZashi.dismissFailure(failure) },
        ),
        message = stringRes(R.string.wallet_reset_failed),
        recoveryAccess = currentRecoveryGrant(),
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
                subtitle = stringRes(
                    if (isKeepFilesChecked) {
                        R.string.deleteWallet_metadataRestore
                    } else {
                        R.string.deleteWallet_metadataWarn2
                    }
                ),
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

    private fun onCheckboxToggled() {
        confirmationDialogFlow.value = null
        isKeepFilesChecked.update { !it }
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
        if (resetZashi.isPending.value) onConfirmReset(canReview, awaitHost) else {
            showConfirmation(canReview, awaitHost)
        }
    }

    private fun showConfirmation(
        canReview: () -> Boolean,
        awaitHost: suspend () -> Boolean,
    ) {
        val keep = isKeepFilesChecked.value
        lateinit var sheet: ZashiConfirmationState
        sheet = ZashiConfirmationState.destructive(
            title = stringRes(R.string.deleteWallet_review_title),
            message = resetBackupWarning(keep),
            primaryText = stringRes(R.string.deleteWallet_actionButtonTitle),
            secondaryText = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
            onPrimary = {
                if (confirmationDialogFlow.compareAndSet(sheet, null) && canReview()) {
                    onConfirmReset({ canReview() && isKeepFilesChecked.value == keep }, awaitHost)
                }
            },
            onBack = { confirmationDialogFlow.compareAndSet(sheet, null) },
        )
        confirmationDialogFlow.value = sheet
    }

    private fun onConfirmReset(
        permits: () -> Boolean,
        awaitHost: suspend () -> Boolean,
    ) {
        confirmationDialogFlow.value = null
        resetLce.guardLoading {
            val keepFiles = isKeepFilesChecked.value
            resetLce.execute {
                runCatchingRecoverable { resetZashi(keepFiles, permits, awaitHost) }.onFailure {
                    if (!resetZashi.isPending.value) throw it
                }
            }
        }
    }
}

internal fun resetBackupWarning(keep: Boolean) =
    stringRes(if (keep) R.string.deleteWallet_sheet_msg else R.string.deleteWallet_sheet_delete)
