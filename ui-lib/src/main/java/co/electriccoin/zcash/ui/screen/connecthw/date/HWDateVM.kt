package co.electriccoin.zcash.ui.screen.connecthw.date

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.SdkSynchronizer
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.YearMonthWheelConfirmation
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.WalletFixture
import co.electriccoin.zcash.ui.screen.common.BirthdayEstimateRequest
import co.electriccoin.zcash.ui.screen.common.BirthdayPickerState
import co.electriccoin.zcash.ui.screen.connecthw.brandingOf
import co.electriccoin.zcash.ui.screen.connecthw.observeEnrollmentFinalization
import co.electriccoin.zcash.ui.screen.connecthw.estimation.HWEstimationArgs
import co.electriccoin.zcash.ui.screen.connecthw.height.HWHeightArgs
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.time.YearMonth
import java.time.ZoneId
import kotlin.time.toKotlinInstant
import co.electriccoin.zcash.ui.design.R as DesignR

/**
 * Picks the month the enrolled account first transacted in, and estimates the birthday height from
 * it. The picker starts on Sapling activation for every enrollment. The heading and the text under
 * it come from the branding when it sets them, as a view-only import does.
 */
class HWDateVM(
    private val args: HWDateArgs,
    private val createHWWalletAccount: CreateHWWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val application: Application,
    private val errorStateMapper: ErrorMapperUseCase,
    viewOnlyContent: ViewOnlyContent,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        estimateRequest.retire()
        super.onCleared()
    }
    private val branding = brandingOf(args.enrollment, viewOnlyContent)
    private val selection = MutableStateFlow(WalletFixture.SAPLING_ACTIVATION_YEAR_MONTH)
    private val estimateLce = mutableLce<Unit>()
    private val estimateRequest = BirthdayEstimateRequest(navigationRouter, sourceEntryId)
    private val wheelConfirmation = YearMonthWheelConfirmation()
    private val finalizationLce = mutableLce<Unit>()
    private var navigationJob: Job? = null

    internal val finalization =
        observeEnrollmentFinalization(args.enrollment, createHWWalletAccount, finalizationLce, sourceEntryId)

    val state: StateFlow<LceState<BirthdayPickerState>> =
        combine(selection, estimateLce.state, finalizationLce.state) { yearMonth, estimate, finish ->
            createState(yearMonth, estimate.loading || finish.loading)
        }.withLce(groupLce(estimateLce, finalizationLce), errorStateMapper::mapToState)
            .stateIn(this, LceState(content = createState(selection.value, false)))

    init {
        if (!createHWWalletAccount.isReady(args.enrollment)) {
            navigationRouter.backToRoot()
        }
    }

    private fun createState(yearMonth: YearMonth, isLoading: Boolean) =
        BirthdayPickerState(
            title = null,
            subtitle = branding.dateTitle ?: stringRes(R.string.restoreWallet_birthday_estimateDate_title),
            message = branding.dateSubtitle ?: stringRes(R.string.firstWalletTransactionSubtitleHWWallet),
            logo = branding.logo,
            selection = yearMonth,
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.general_next),
                    isLoading = isLoading,
                    isEnabled = !isLoading,
                ),
            wheelConfirmation = wheelConfirmation,
            confirmSelection = { onEstimateClick(yearMonth, it) },
            secondaryButton =
                ButtonState(
                    text = branding.enterBlockHeightManually,
                    onClick = ::onEnterBlockHeightClick,
                ),
            dialogButton =
                IconButtonState(
                    icon = R.drawable.ic_help,
                    contentDescription = stringRes(DesignR.string.accessibility_wallet_birthday_help),
                    onClick = ::onInfoClick,
                ),
            onBack = ::onBack,
            onYearMonthChange = ::onYearMonthChange,
            secondaryButtonTestTag = branding.enterManuallyTestTag,
        )

    private fun onEstimateClick(yearMonth: YearMonth, stillSelected: () -> Boolean) =
        estimateLce.guardLoading {
            if (yearMonth != selection.value || !stillSelected()) return@guardLoading
            if (navigationJob?.isActive == true || finalizationLce.state.value.loading ||
                createHWWalletAccount.committedBirthday(args.enrollment) != null
            ) {
                return@guardLoading
            }
            val isCurrentRequest = estimateRequest.start()
            estimateLce.execute { estimateBirthday(yearMonth, stillSelected, isCurrentRequest) }
        }

    private suspend fun estimateBirthday(
        yearMonth: YearMonth,
        stillSelected: () -> Boolean,
        isCurrentRequest: () -> Boolean,
    ) {
        val ownsSelection = {
            isCurrentRequest() && yearMonth == selection.value && navigationJob?.isActive != true &&
                createHWWalletAccount.committedBirthday(args.enrollment) == null
        }
        if (!ownsSelection() || !stillSelected()) return
        val instant =
            yearMonth
                .atDay(1)
                .atStartOfDay()
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toKotlinInstant()
        val bday =
            SdkSynchronizer.estimateBirthdayHeight(
                context = application,
                date = instant,
                network = VersionInfo.NETWORK,
            )
        currentCoroutineContext().ensureActive()
        navigationRouter.stageResultFrom(sourceEntryId, isStillAllowed = ownsSelection, deliveryReady = stillSelected) {
            NavigationCommand.Forward(listOf(HWEstimationArgs(args.enrollment, bday.value)))
        }
    }

    private fun onEnterBlockHeightClick() {
        if (createHWWalletAccount.committedBirthday(args.enrollment) != null) return
        leaveDate {
            if (createHWWalletAccount.committedBirthday(args.enrollment) == null) {
                NavigationCommand.Forward(listOf(HWHeightArgs(args.enrollment)))
            } else {
                null
            }
        }
    }

    private fun onBack() = leaveDate { NavigationCommand.Back }

    private fun leaveDate(command: () -> NavigationCommand?) {
        if (finalizationLce.state.value.loading || navigationJob?.isActive == true) return
        estimateLce.cancel()
        estimateRequest.retire()
        navigationJob = viewModelScope.launch {
            navigationRouter.commitFrom(
                sourceEntryId, isStillAllowed = { !finalizationLce.state.value.loading }, buildCommand = command,
            )
        }
    }

    private fun onInfoClick() {
        viewModelScope.launch {
            navigationRouter.commitFrom(
                sourceEntryId,
                isStillAllowed = { createHWWalletAccount.committedBirthday(args.enrollment) == null },
            ) { NavigationCommand.Forward(listOf(HeightInfoArgs)) }
        }
    }

    private fun onYearMonthChange(yearMonth: YearMonth) {
        if (selection.value != yearMonth && createHWWalletAccount.committedBirthday(args.enrollment) == null) {
            estimateLce.cancel()
            estimateRequest.retire()
            selection.value = yearMonth
        }
    }
}
