package co.electriccoin.zcash.ui.screen.restore.date

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.SdkSynchronizer
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.captureForegroundAction
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.LceState
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.YearMonthWheelConfirmation
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.WalletFixture
import co.electriccoin.zcash.ui.screen.common.BirthdayEstimateRequest
import co.electriccoin.zcash.ui.screen.common.BirthdayPickerState
import co.electriccoin.zcash.ui.screen.restore.estimation.RestoreEstimationArgs
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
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

class RestoreDateVM(
    private val args: RestoreDateArgs,
    private val navigationRouter: NavigationRouter,
    private val application: Application,
    private val errorStateMapper: ErrorMapperUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        estimateRequest.retire()
        super.onCleared()
    }

    @Suppress("MagicNumber")
    private val selection = MutableStateFlow(WalletFixture.SAPLING_ACTIVATION_YEAR_MONTH)
    private val estimateLce = mutableLce<Unit>()
    private val estimateRequest = BirthdayEstimateRequest(navigationRouter, sourceEntryId)
    private val wheelConfirmation = YearMonthWheelConfirmation()
    private var backJob: Job? = null

    val state: StateFlow<LceState<BirthdayPickerState>> =
        combine(selection, estimateLce.state) { yearMonth, estimate ->
            createState(yearMonth, estimate.loading)
        }.withLce(estimateLce) { errorStateMapper.mapToState(it, supportWithoutDiagnostics = true) }
            .stateIn(this, LceState(content = createState(selection.value, false)))

    private fun createState(selection: YearMonth, isLoading: Boolean) =
        BirthdayPickerState(
            title = stringRes(R.string.root_existingWallet_restore),
            message = stringRes(R.string.firstWalletTransactionSubtitleRestore),
            logo = null,
            primaryButton =
                ButtonState(
                    text = stringRes(R.string.general_next),
                    isLoading = isLoading,
                ),
            wheelConfirmation = wheelConfirmation,
            confirmSelection = { onEstimateClick(selection, it) },
            secondaryButton = null,
            dialogButton =
                IconButtonState(
                    icon = R.drawable.ic_help,
                    contentDescription = stringRes(DesignR.string.accessibility_wallet_birthday_help),
                    onClick = ::onInfoButtonClick,
                ),
            onBack = ::onBack,
            onYearMonthChange = ::onYearMonthChange,
            selection = selection
        )

    private fun onEstimateClick(yearMonth: YearMonth, stillSelected: () -> Boolean) {
        if (yearMonth != selection.value || backJob?.isActive == true || !stillSelected()) return
        val isCurrentRequest = estimateRequest.start()
        val ownsSelection = { isCurrentRequest() && yearMonth == selection.value && backJob?.isActive != true }
        estimateLce.execute {
            if (!ownsSelection() || !stillSelected()) return@execute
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
                    network = VersionInfo.NETWORK
                )
            currentCoroutineContext().ensureActive()
            navigationRouter.stageResultFrom(
                sourceEntryId, isStillAllowed = ownsSelection, deliveryReady = stillSelected,
            ) {
                NavigationCommand.Forward(
                    listOf(RestoreEstimationArgs(sessionId = args.sessionId, blockHeight = bday.value))
                )
            }
        }
    }

    private fun onBack() {
        if (backJob?.isActive == true) return
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return
        estimateLce.cancel()
        estimateRequest.retire()
        backJob = viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Back }
        }
    }

    private fun onInfoButtonClick() {
        val ownsVisit = navigationRouter.captureForegroundAction(sourceEntryId) ?: return
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, ownsVisit) { NavigationCommand.Forward(listOf(SeedInfo)) }
        }
    }

    private fun onYearMonthChange(yearMonth: YearMonth) {
        if (selection.value == yearMonth) return
        estimateLce.cancel()
        estimateRequest.retire()
        selection.value = yearMonth
    }
}
