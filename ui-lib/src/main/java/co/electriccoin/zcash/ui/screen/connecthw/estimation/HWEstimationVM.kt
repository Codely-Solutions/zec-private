package co.electriccoin.zcash.ui.screen.connecthw.estimation

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.CopyToClipboardUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByNumber
import co.electriccoin.zcash.ui.screen.common.EstimatedBlockHeightState
import co.electriccoin.zcash.ui.screen.connecthw.brandingOf
import co.electriccoin.zcash.ui.screen.connecthw.executeEnrollment
import co.electriccoin.zcash.ui.screen.connecthw.observeEnrollmentFinalization
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * Confirms the estimated birthday height and imports the enrolled hardware-wallet account at it; a
 * view-only import stores the height and goes on to name the account instead.
 */
class HWEstimationVM(
    private val args: HWEstimationArgs,
    private val createHWWalletAccount: CreateHWWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val errorStateMapper: ErrorMapperUseCase,
    private val copyToClipboard: CopyToClipboardUseCase,
    viewOnlyContent: ViewOnlyContent,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    private val branding = brandingOf(args.enrollment, viewOnlyContent)
    private val createAccountLce = mutableLce<Unit>()

    internal val finalization =
        observeEnrollmentFinalization(args.enrollment, createHWWalletAccount, createAccountLce, sourceEntryId)

    val state: StateFlow<LceState<EstimatedBlockHeightState>> =
        createAccountLce.state
            .map { lce -> createState(isLoading = lce.loading) }
            .withLce(createAccountLce, errorStateMapper::mapToState)
            .stateIn(this, LceState(content = createState(isLoading = false)))

    init {
        if (!createHWWalletAccount.isReady(args.enrollment)) {
            navigationRouter.backToRoot()
        }
    }

    private fun createState(
        isLoading: Boolean,
    ) = EstimatedBlockHeightState(
        title = null,
        logo = branding.logo,
        dialogButton =
            IconButtonState(
                icon = R.drawable.ic_help,
                contentDescription = stringRes(DesignR.string.accessibility_wallet_birthday_help),
                onClick = ::onInfoClick,
            ),
        onBack = ::onBack,
        blockHeightText = stringResByNumber(args.blockHeight, 0),
        copyButton =
            ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.receive_copy),
                icon = R.drawable.ic_copy,
                onClick = ::onCopyClick,
            ),
        primaryButton =
            ButtonState(
                text = branding.connect,
                isEnabled = !isLoading,
                isLoading = isLoading,
                onClick = ::onConfirmClick,
                hapticFeedbackType = HapticFeedbackType.Confirm,
            ),
    )

    /**
     * A second tap while the import runs is ignored: restarting would cancel the running import
     * inside the SDK call, after the account exists but before it is selected.
     */
    private fun onConfirmClick() =
        createAccountLce.guardLoading {
            if (createHWWalletAccount.committedBirthday(args.enrollment) != null) return@guardLoading
            createAccountLce.executeEnrollment(createHWWalletAccount, sourceEntryId) { permitsEntry ->
                createHWWalletAccount(
                    args.enrollment, BlockHeight.new(args.blockHeight), sourceEntryId, permitsEntry,
                )
            }
        }

    private fun onInfoClick() {
        if (createHWWalletAccount.committedBirthday(args.enrollment) == null) navigationRouter.forward(HeightInfoArgs)
    }

    private fun onCopyClick() {
        if (navigationRouter.isForegroundAtEntry(sourceEntryId)) copyToClipboard(args.blockHeight.toString())
    }

    private fun onBack() = createAccountLce.guardLoading { navigationRouter.back() }
}
