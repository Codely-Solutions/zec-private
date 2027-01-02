package co.electriccoin.zcash.ui.screen.restore.tor

import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.usecase.RestoreWalletUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.CheckboxState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.restore.seed.RestoreSeedVM
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update

class RestoreTorVM(
    private val args: RestoreTorArgs,
    private val sessionOwner: RestoreSeedVM,
    private val navigationRouter: NavigationRouter,
    private val restoreWallet: RestoreWalletUseCase,
    private val errorStateMapper: ErrorMapperUseCase,
) : ViewModel() {
    private val isChecked = sessionOwner.restoreSession.torChoice(args.sessionId) ?: MutableStateFlow(false)
    private val restoreLce = mutableLce<Unit>()

    val state: StateFlow<LceState<RestoreTorState>> =
        combine(isChecked, restoreLce.state) { checked, restore ->
            createState(checked, restore.loading)
        }.withLce(restoreLce) {
            errorStateMapper.mapToState(it, message = stringRes(R.string.wallet_initialization_failed))
        }
            .stateIn(this, LceState(content = createState(isChecked.value, false)))

    private fun createState(isChecked: Boolean, isLoading: Boolean): RestoreTorState =
        RestoreTorState(
            blockHeight = args.blockHeight,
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
                    onClick = { onRestoreWalletClick(this.isChecked.value) },
                ),
            secondary =
                ButtonState(
                    text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                    isEnabled = !isLoading,
                    onClick = ::onBack,
                ),
            onBack = ::onBack
        )

    private fun onBack() {
        if (!restoreLce.state.value.loading) navigationRouter.back()
    }

    private fun onRestoreWalletClick(isChecked: Boolean) =
        if (!restoreLce.state.value.loading) restoreLce.execute {
            val session = sessionOwner.restoreSession
            val seed = session.resolve(args.sessionId) ?: return@execute
            restoreWallet(
                seedPhrase = seed,
                enableTor = isChecked,
                birthday = BlockHeight.new(args.blockHeight)
            )
            session.clear(args.sessionId)
        } else Unit
}
