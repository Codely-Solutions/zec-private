package co.electriccoin.zcash.ui.screen.resync.date

import android.app.Application
import androidx.lifecycle.ViewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import cash.z.ecc.android.sdk.SdkSynchronizer
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.VersionInfo
import co.electriccoin.zcash.ui.common.model.exitOnLoadFailure
import co.electriccoin.zcash.ui.common.model.groupLce
import co.electriccoin.zcash.ui.common.model.guardLoading
import co.electriccoin.zcash.ui.common.model.mutableLce
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.withLce
import co.electriccoin.zcash.ui.common.usecase.GetResyncDataFromHeightUseCase
import co.electriccoin.zcash.ui.common.usecase.ResyncErrorMapperUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.YearMonthWheelConfirmation
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.BirthdayPickerState
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightArgs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import java.time.YearMonth
import java.time.ZoneId
import kotlin.time.toKotlinInstant

class ResyncDateVM(
    private val args: ResyncDateArgs,
    private val navigationRouter: NavigationRouter,
    private val application: Application,
    private val getResyncDataFromHeight: GetResyncDataFromHeightUseCase,
    private val errorStateMapper: ResyncErrorMapperUseCase,
) : ViewModel() {
    private val initLce = mutableLce<YearMonth>()
    private val estimateLce = mutableLce<Unit>()
    private val wheelConfirmation = YearMonthWheelConfirmation()
    private val selectionOverride = MutableStateFlow<YearMonth?>(null)

    init {
        initLce.execute {
            getResyncDataFromHeight(BlockHeight.new(args.initialBlockHeight))
        }
    }

    val state =
        combine(
            initLce.state,
            selectionOverride,
            estimateLce.state,
        ) { init, override, estimate ->
            val yearMonth = override ?: init.success ?: return@combine null
            createState(yearMonth, isLoading = estimate.loading)
        }.withLce(groupLce(initLce, estimateLce)) { error ->
            errorStateMapper.mapToState(error.exitOnLoadFailure(initLce, ::onBack))
        }
            .stateIn(this)

    private fun createState(
        selection: YearMonth,
        isLoading: Boolean,
    ) = BirthdayPickerState(
        title = stringRes(R.string.resyncWallet_title),
        message = stringRes(R.string.firstWalletTransactionSubtitleResync),
        logo = null,
        primaryButton =
            ButtonState(
                text = stringRes(R.string.general_next),
                isLoading = isLoading,
            ),
        wheelConfirmation = wheelConfirmation,
        confirmSelection = { onEstimateClick(selection, it) },
        secondaryButton =
            ButtonState(
                text = stringRes(R.string.keystone_addHWWallet_enterManually),
                onClick = ::onEnterBlockHeightClick,
            ),
        dialogButton =
            IconButtonState(
                icon = R.drawable.ic_help,
                onClick = ::onInfoClick,
            ),
        onBack = ::onBack,
        onYearMonthChange = ::onYearMonthChange,
        selection = selection
    )

    private fun onEstimateClick(yearMonth: YearMonth, stillSelected: () -> Boolean) =
        estimateLce.guardLoading {
            val canEstimate = {
                yearMonth == (selectionOverride.value ?: initLce.state.value.success) && stillSelected()
            }
            if (!canEstimate()) return@guardLoading
            estimateLce.execute {
                if (!canEstimate()) return@execute
                val instant =
                    yearMonth
                        .atDay(1)
                        .atStartOfDay()
                        .atZone(ZoneId.systemDefault())
                        .toInstant()
                        .toKotlinInstant()
                val height =
                    SdkSynchronizer.estimateBirthdayHeight(
                        context = application,
                        date = instant,
                        network = VersionInfo.NETWORK
                    )
                currentCoroutineContext().ensureActive()
                if (!canEstimate()) return@execute
                navigationRouter.custom { current ->
                    if (current?.destination?.hasRoute<ResyncDateArgs>() == true &&
                        current.toRoute<ResyncDateArgs>() == args && canEstimate()
                    ) {
                        val next = ResyncEstimationArgs(uuid = args.uuid, blockHeight = height.value)
                        NavigationCommand.Forward(listOf(next))
                    } else {
                        null
                    }
                }
            }
        }

    private fun onBack() = navigationRouter.back()

    private fun onEnterBlockHeightClick() = navigationRouter.forward(ResyncHeightArgs)

    private fun onInfoClick() = navigationRouter.forward(HeightInfoArgs)

    private fun onYearMonthChange(yearMonth: YearMonth) = selectionOverride.update { yearMonth }
}
