package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.common.model.LceError
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.repository.WalletInitializationConflictException
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedArgs
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class RestoreTorVM(
    private val args: RestoreTorArgs,
    private val seedEntry: RestoreSeedVM,
    private val navigationRouter: NavigationRouter,
    private val restoreWallet: RestoreWalletUseCase,
    private val errorStateMapper: ErrorMapperUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val isChecked = MutableStateFlow(false)
    private var lastAttemptTor: Boolean? = null
    private val restoreLce = mutableLce<Unit>()
    private var dismissal: Job? = null
    private val reopening = MutableStateFlow(0L)

    internal val reopenRequests = reopening.asStateFlow()

    val state: StateFlow<LceState<RestoreTorState>> =
        combine(isChecked, restoreLce.state) { checked, restore ->
            createState(checked, restore.loading)
        }.withLce(restoreLce) {
            val conflict = it.cause is WalletInitializationConflictException
            val message =
                if (conflict) R.string.wallet_initialization_conflict else R.string.wallet_initialization_failed
            val sheet = errorStateMapper.mapToState(it, message = stringRes(message), supportWithoutDiagnostics = true)
            if (conflict) {
                val close = sheet.state.primaryAction.copy(
                    text = stringRes(R.string.general_close),
                    onClick = it.dismiss,
                )
                sheet.copy(state = sheet.state.copy(primaryAction = close))
            } else {
                sheet
            }
        }
            .stateIn(this, LceState(content = createState(isChecked.value, false)))

    private fun createState(isChecked: Boolean, isLoading: Boolean): RestoreTorState =
        RestoreTorState(
            checkbox =
                CheckboxState(
                    title = stringRes(R.string.torSettingsSheet_title),
                    subtitle = stringRes(R.string.torSettingsSheet_desc),
                    isChecked = isChecked,
                    onClick = { if (!restoreLce.state.value.loading) this.isChecked.update { !it } }
                ),
            primary =
                ButtonState(
                    text = stringRes(R.string.root_existingWallet_restore),
                    isLoading = isLoading,
                    onClick = { onRestoreWalletClick() },
                ),
            secondary =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                    isEnabled = !isLoading,
                    onClick = { onBack() },
                ),
            onBack = { onBack() }
        )

    internal fun canDismiss() = !restoreLce.state.value.loading

    private fun onBack(canLeave: () -> Boolean = { true }) {
        if (dismissal?.isActive == true) return
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId)
        if (ownsVisit == null || !canLeave() || !canDismiss()) {
            reopening.update { it + 1 }
            return
        }
        val attemptedTor = lastAttemptTor
        val attemptedSeed = attemptedTor?.let { seedEntry.restoreSession.resolve(args.sessionId) }
        dismissal = viewModelScope.launch {
            val left = navigationRouter.commitFrom(
                sourceEntryId,
                isStillAllowed = { ownsVisit() && canLeave() && canDismiss() },
                onCommitted = {
                    if (attemptedTor != null && attemptedSeed != null) {
                        restoreWallet.abandonUnwrittenRestore(
                            attemptedSeed, BlockHeight.new(args.blockHeight), attemptedTor,
                        )
                    }
                },
            ) { NavigationCommand.Back }
            if (!left) reopening.update { it + 1 }
        }
    }

    internal fun bindSetupOwner(
        state: LceState<RestoreTorState>,
        canStart: () -> Boolean,
    ): LceState<RestoreTorState> {
        val content = state.content ?: return state
        val restore = { onRestoreWalletClick(canStart) }
        val back = { onBack(canStart) }
        val error = state.error?.let {
            when (it) {
                is LceError.BottomSheet -> {
                    val action = it.state.primaryAction.copy(onClick = { runErrorAction(it, canStart) })
                    it.copy(state = it.state.copy(primaryAction = action))
                }
            }
        }
        return state.copy(
            content = content.copy(
                primary = content.primary.copy(onClick = restore),
                secondary = content.secondary.copy(onClick = back),
                onBack = back,
            ),
            error = error,
        )
    }

    private fun runErrorAction(error: LceError.BottomSheet, canStart: () -> Boolean) {
        val failure = restoreLce.state.value.error ?: return
        if (!canStart() || state.value.error !== error || error.state.onBack !== failure.dismiss) return
        if (failure.cause is WalletInitializationConflictException) {
            failure.dismiss()
        } else {
            onRestoreWalletClick(canStart, retry = true)
        }
    }

    private fun onRestoreWalletClick(canStart: () -> Boolean = { true }, retry: Boolean = false) {
        val enableTor = (if (retry) lastAttemptTor else isChecked.value) ?: return
        if (!canStart() || !canDismiss() || dismissal?.isActive == true) return
        restoreLce.execute {
            if (!canStart()) return@execute
            val seed = seedEntry.restoreSession.resolve(args.sessionId)
            if (seed == null) {
                navigationRouter.backTo(RestoreSeedArgs::class)
            } else {
                val priorAttemptTor = lastAttemptTor
                try {
                    lastAttemptTor = enableTor
                    restoreWallet(
                        seedPhrase = seed,
                        enableTor = enableTor,
                        birthday = BlockHeight.new(args.blockHeight),
                        canStart = canStart,
                    )
                    seedEntry.completeRestore(args.sessionId)
                } catch (e: WalletInitializationConflictException) {
                    lastAttemptTor = priorAttemptTor
                    if (!canStart()) return@execute
                    throw e
                }
            }
        }
    }
}
