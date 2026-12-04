package co.electriccoin.zcash.ui.screen.restore.estimation

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.common.EstimatedBlockHeightState
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorArgs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import co.electriccoin.zcash.ui.design.R as DesignR

class RestoreEstimationVM(
    private val args: RestoreEstimationArgs,
    private val navigationRouter: NavigationRouter,
    private val copyToClipboard: CopyToClipboardUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    val state: StateFlow<EstimatedBlockHeightState> = MutableStateFlow(createState()).asStateFlow()

    private fun createState() =
        EstimatedBlockHeightState(
            title = stringRes(R.string.root_existingWallet_restore),
            logo = null,
            dialogButton =
                IconButtonState(
                    icon = R.drawable.ic_help,
                    contentDescription = stringRes(DesignR.string.accessibility_wallet_birthday_help),
                    onClick = ::onInfoButtonClick,
                ),
            onBack = ::onBack,
            blockHeightText = stringResByNumber(args.blockHeight, 0),
            copyButton =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.receive_copy),
                    icon = R.drawable.ic_copy,
                    onClick = ::onCopyClick
                ),
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.root_existingWallet_restore),
                    onClick = ::onRestoreClick,
                    hapticFeedbackType = HapticFeedbackType.Confirm
                ),
        )

    private fun onCopyClick() {
        copyToClipboard(
            value = args.blockHeight.toString()
        )
    }

    private fun onRestoreClick() {
        forward(RestoreTorArgs(sessionId = args.sessionId, blockHeight = args.blockHeight))
    }

    private fun onBack() {
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back }
        }
    }

    private fun onInfoButtonClick() = forward(SeedInfo)

    private fun forward(route: Any) {
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Forward(listOf(route)) }
        }
    }
}
