package co.electriccoin.zcash.ui.screen.exportvk.confirm

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.common.model.VKType
import co.electriccoin.zcash.ui.common.usecase.GetVKUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class ExportVKConfirmVM(
    private val args: ExportVKConfirmArgs,
    private val navigationRouter: NavigationRouter,
    private val getVK: GetVKUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val checked = MutableStateFlow(setOf<Int>())

    val state =
        combine(
            checked,
            getVK.watchReview(args.reviewId, VKType.FULL).onEach { current ->
                if (!current) getVK.endReview(args.reviewId)
            },
            ::createState,
        ).stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private fun createState(checked: Set<Int>, current: Boolean): ExportVKConfirmState {
        if (!current) {
            return ExportVKConfirmState(
                checkboxes = emptyList(),
                cancelButton = ButtonState(text = stringRes(R.string.general_back), onClick = ::onBack),
                exportButton = null,
                onBack = ::onBack,
            )
        }
        return ExportVKConfirmState(
            checkboxes =
                CONSENT_TITLES.mapIndexed { index, title ->
                    CheckboxState(
                        title = stringRes(title),
                        isChecked = index in checked,
                        onClick = { onCheckboxClick(index) }
                    )
                },
            cancelButton =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                    onClick = ::onBack
                ),
            exportButton =
                ButtonState(
                    text = stringRes(R.string.exportViewingKey_confirm_export),
                    isEnabled = checked.size == CONSENT_TITLES.size,
                    onClick = ::onExportClick
                ),
            onBack = ::onBack
        )
    }

    private fun onCheckboxClick(index: Int) =
        checked.update { current -> if (index in current) current - index else current + index }

    private fun onExportClick() = navigateFromConsent {
        if (checked.value.size == CONSENT_TITLES.size && getVK.approveFullKey(args.reviewId)) {
            NavigationCommand.ReplaceFrom(ExportVKArgs::class, listOf(VKDetailArgs(VKType.FULL, args.reviewId)))
        } else {
            null
        }
    }

    private fun onBack() = navigateFromConsent {
        getVK.endReview(args.reviewId)
        NavigationCommand.Back
    }

    private fun navigateFromConsent(command: () -> NavigationCommand?) {
        if (!navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, isStillAllowed = {
                navigationRouter.isAtActivation(origin, continuousForeground = true)
            }, buildCommand = command)
        }
    }
}

private val CONSENT_TITLES =
    listOf(
        R.string.exportViewingKey_confirm_check_reveals,
        R.string.exportViewingKey_confirm_check_trust,
        R.string.exportViewingKey_confirm_check_undone,
    )
