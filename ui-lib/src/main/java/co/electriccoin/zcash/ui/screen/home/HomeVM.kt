package co.electriccoin.zcash.ui.screen.home

import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldVisit
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.WalletSnapshotDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationHomeMessageSource
import co.electriccoin.zcash.ui.common.provider.ShieldFundsInfoProvider
import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import co.electriccoin.zcash.ui.common.repository.MigrationHomeMessage
import co.electriccoin.zcash.ui.common.usecase.GetHomeMessageUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.screen.home.shieldfunds.matchesShieldOffer
import co.electriccoin.zcash.ui.common.usecase.IsRestoreSuccessDialogVisibleUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToNearPayUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToReceiveUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSendUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToVotingUseCase
import co.electriccoin.zcash.ui.common.usecase.ShieldFundsFromMessageUseCase
import co.electriccoin.zcash.ui.common.voting.VotingHomeHooks
import co.electriccoin.zcash.ui.design.component.BigIconButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInArgs
import co.electriccoin.zcash.ui.screen.home.backup.SeedBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupDetail
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupMessageState
import co.electriccoin.zcash.ui.screen.home.coinholderpolling.CoinholderPollingMessageState
import co.electriccoin.zcash.ui.screen.home.currency.EnableCurrencyConversionMessageState
import co.electriccoin.zcash.ui.screen.home.disconnected.WalletDisconnectedInfo
import co.electriccoin.zcash.ui.screen.home.disconnected.WalletDisconnectedMessageState
import co.electriccoin.zcash.ui.screen.home.error.WalletErrorMessageState
import co.electriccoin.zcash.ui.screen.home.reporting.CrashReportMessageState
import co.electriccoin.zcash.ui.screen.home.reporting.CrashReportOptIn
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringInfo
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringMessageState
import co.electriccoin.zcash.ui.screen.home.resyncing.WalletResyncingInfo
import co.electriccoin.zcash.ui.screen.home.resyncing.WalletResyncingMessageState
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo
import co.electriccoin.zcash.ui.screen.home.syncing.WalletSyncingInfo
import co.electriccoin.zcash.ui.screen.home.syncing.WalletSyncingMessageState
import co.electriccoin.zcash.ui.screen.home.tor.EnableTorMessageState
import co.electriccoin.zcash.ui.screen.home.updating.WalletUpdatingInfo
import co.electriccoin.zcash.ui.screen.home.updating.WalletUpdatingMessageState
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenFlow
import co.electriccoin.zcash.ui.screen.tor.optin.TorOptInArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@Suppress("TooManyFunctions")
class HomeVM(
    getHomeMessage: GetHomeMessageUseCase,
    shieldFundsInfoProvider: ShieldFundsInfoProvider,
    isRestoreSuccessDialogVisible: IsRestoreSuccessDialogVisibleUseCase,
    private val navigationRouter: NavigationRouter,
    private val shieldFundsFromMessage: ShieldFundsFromMessageUseCase,
    private val navigateToError: NavigateToErrorUseCase,
    private val navigateToReceive: NavigateToReceiveUseCase,
    private val navigateToSend: NavigateToSendUseCase,
    private val navigateToNearPay: NavigateToNearPayUseCase,
    private val navigateToSwap: NavigateToSwapUseCase,
    private val navigateToVoting: NavigateToVotingUseCase,
    private val votingHomeHooks: VotingHomeHooks,
    private val migrationHomeMessageSource: MigrationHomeMessageSource,
    private val homeMessageMapper: HomeMessageMapper,
    walletSnapshotDataSource: WalletSnapshotDataSource,
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
) : ViewModel() {
    private var hasSyncErrorBeenShown = false
    private var hasRestoreSuccessBeenShown = false
    private var hasAttemptedPendingVotingRouteRecovery = false
    private var hasRecoveredPendingVotingRoute = false
    private var hasResumedShareTracking = false

    // RootNavGraph checks recovery when Home is resumed. Running it at first composition
    // can reopen Progress just as the user returns from it.

    private val messageData =
        getHomeMessage
            .observe()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.Eagerly,
                initialValue = null
            )

    // Disconnect grace and higher priority banners can hide a fault without resolving it.
    private val syncFault =
        walletSnapshotDataSource.observe()
            .map { it?.visibleSyncError }
            .distinctUntilChanged()
            .onEach { if (it == null) hasSyncErrorBeenShown = false }
            .stateIn(viewModelScope, SharingStarted.Eagerly, walletSnapshotDataSource.observe().value?.visibleSyncError)

    internal val shieldVisit = MutableStateFlow<ShieldVisit?>(null)

    private val messageState =
        combine(
            messageData,
            shieldFundsInfoProvider.observe(),
            shieldVisit,
            getSelectedWalletAccount.observe(),
        ) { message, info, visit, account ->
            if (message is HomeMessageData.ShieldFunds &&
                account?.matchesShieldOffer(message.owner, message.zatoshi) != true
            ) {
                null
            } else {
                createMessageState(message, info, visit)
            }
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(0, 0),
            initialValue = null
        )

    private val isRestoreDialogVisible: Flow<Boolean?> =
        isRestoreSuccessDialogVisible
            .observe()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    // SYNCED can precede the wallet summary. Keep optional prompts out of a pending scan.
    private val isSyncComplete: Flow<Boolean> =
        walletSnapshotDataSource
            .observe()
            .map { it?.isFullySynced == true }
            .distinctUntilChanged()

    /**
     * Whether the selected account can spend, by its type; spendable until the account has loaded,
     * the case of every wallet without a view-only account.
     */
    private val isSpendable: Flow<Boolean> =
        getSelectedWalletAccount
            .observe()
            .map { it?.isSpendable ?: true }
            .distinctUntilChanged()

    val state: StateFlow<HomeState?> =
        combine(
            messageState,
            isSyncComplete,
            isSpendable,
        ) { messageState, isSyncComplete, isSpendable ->
            createState(messageState, isSyncComplete, isSpendable)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT, Duration.ZERO),
            initialValue = null
        )

    val uiLifecyclePipeline =
        combine(
            messageData,
            isRestoreDialogVisible,
            syncFault,
        ) { message, isRestoreVisible, fault ->
            if (!hasAttemptedPendingVotingRouteRecovery) {
                hasAttemptedPendingVotingRouteRecovery = true
                hasRecoveredPendingVotingRoute = votingHomeHooks.recoverPendingRouteIfNeeded()
            }

            if (!hasResumedShareTracking) {
                hasResumedShareTracking = true
                votingHomeHooks.resumePendingShareTracking()
            }

            if (fault != null) {
                if (!hasSyncErrorBeenShown && message is HomeMessageData.Error && message.synchronizerError == fault) {
                    hasSyncErrorBeenShown = navigateToError.navigateToSyncError(message)
                }
                return@combine
            }

            if (!hasRecoveredPendingVotingRoute && isRestoreVisible == true && !hasRestoreSuccessBeenShown) {
                hasRestoreSuccessBeenShown = true
                navigationRouter.forward(KeepOpenArgs(KeepOpenFlow.RESTORE))
            }
        }.map { }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(1.seconds, Duration.ZERO),
                initialValue = Unit
            )

    private var onPayButtonClickJob: Job? = null

    private var onSwapButtonClick: Job? = null

    /**
     * An account that cannot spend shows only Receive and Swap: Send and Pay are hidden, not
     * disabled. Swap stays because it also swaps into the account; its spend direction is refused
     * when the quote would create a proposal.
     */
    private fun createState(
        messageState: HomeMessageState?,
        isSyncComplete: Boolean,
        isSpendable: Boolean,
    ) = HomeState(
        firstButton =
            BigIconButtonState(
                text = stringRes(R.string.tabs_receive),
                icon = R.drawable.ic_home_receive,
                onClick = ::onReceiveButtonClick,
            ),
        secondButton =
            BigIconButtonState(
                text = stringRes(R.string.tabs_send),
                icon = R.drawable.ic_home_send,
                onClick = ::onSendButtonClick,
            ).takeIf { isSpendable },
        thirdButton =
            BigIconButtonState(
                text = stringRes(R.string.crosspay_pay),
                icon = R.drawable.ic_home_pay,
                onClick = ::onPayButtonClick,
            ).takeIf { isSpendable },
        fourthButton =
            BigIconButtonState(
                text = stringRes(R.string.swapAndPay_swap),
                icon = R.drawable.ic_home_swap,
                onClick = ::onSwapButtonClick,
            ),
        message = messageState,
        isSyncComplete = isSyncComplete
    )

    @Suppress("CyclomaticComplexMethod")
    private fun createMessageState(data: HomeMessageData?, isShieldFundsInfoEnabled: Boolean, visit: ShieldVisit?) =
        when (data) {
            is HomeMessageData.Backup -> {
                WalletBackupMessageState(
                    onClick = ::onWalletBackupMessageClick,
                    onButtonClick = ::onWalletBackupMessageButtonClick,
                )
            }

            HomeMessageData.Disconnected -> {
                WalletDisconnectedMessageState(
                    onClick = ::onWalletDisconnectedMessageClick
                )
            }

            HomeMessageData.EnableCurrencyConversion -> {
                EnableCurrencyConversionMessageState(
                    onClick = ::onEnableCurrencyConversionClick,
                    onButtonClick = ::onEnableCurrencyConversionClick
                )
            }

            HomeMessageData.EnableTor -> {
                EnableTorMessageState(
                    onClick = ::onEnableTorClick,
                    onButtonClick = ::onEnableTorClick
                )
            }

            HomeMessageData.CoinholderPolling -> {
                CoinholderPollingMessageState(
                    onClick = ::onCoinholderPollingMessageClick,
                    onButtonClick = ::onCoinholderPollingMessageClick
                )
            }

            is HomeMessageData.Error -> {
                WalletErrorMessageState(
                    onClick = { onWalletErrorMessageClick(data) }
                )
            }

            is HomeMessageData.Resyncing -> {
                WalletResyncingMessageState(
                    onClick = ::onWalletResyncingMessageClick,
                )
            }

            is HomeMessageData.Restoring -> {
                WalletRestoringMessageState(
                    isSpendable = data.isSpendable,
                    progress = data.progress,
                    onClick = ::onWalletRestoringMessageClick
                )
            }

            is HomeMessageData.Syncing -> {
                WalletSyncingMessageState(
                    progress = data.progress,
                    onClick = ::onWalletSyncingMessageClick
                )
            }

            is HomeMessageData.ShieldFunds -> {
                if (visit?.syncing == true) null else homeMessageMapper.createState(
                    data = data,
                    isShieldFundsInfoEnabled = isShieldFundsInfoEnabled,
                    onClick = { if (visit?.permits() == true) navigationRouter.forward(ShieldFundsInfo) },
                    onButtonClick = {
                        if (visit != null) viewModelScope.launch { shieldFundsFromMessage(data, visit) }
                    },
                )
            }

            HomeMessageData.Updating -> {
                WalletUpdatingMessageState(
                    onClick = ::onWalletUpdatingMessageClick
                )
            }

            HomeMessageData.CrashReport -> {
                CrashReportMessageState(
                    onClick = ::onCrashReportMessageClick,
                    onButtonClick = ::onCrashReportMessageClick
                )
            }

            is MigrationHomeMessage -> {
                migrationHomeMessageSource.createMessageState(data)
            }

            null -> {
                null
            }
        }

    private fun onCrashReportMessageClick() = navigationRouter.forward(CrashReportOptIn)

    private fun onSwapButtonClick() {
        if (onSwapButtonClick?.isActive == true) return
        onSwapButtonClick = viewModelScope.launch { navigateToSwap() }
    }

    private fun onSendButtonClick() = viewModelScope.launch { navigateToSend() }

    private fun onReceiveButtonClick() = viewModelScope.launch { navigateToReceive() }

    private fun onPayButtonClick() {
        if (onPayButtonClickJob?.isActive == true) return
        onPayButtonClickJob = viewModelScope.launch { navigateToNearPay() }
    }

    private fun onWalletUpdatingMessageClick() = navigationRouter.forward(WalletUpdatingInfo)

    private fun onWalletSyncingMessageClick() = navigationRouter.forward(WalletSyncingInfo)

    private fun onWalletRestoringMessageClick() = navigationRouter.forward(WalletRestoringInfo)

    private fun onWalletResyncingMessageClick() = navigationRouter.forward(WalletResyncingInfo)

    private fun onEnableTorClick() = navigationRouter.forward(TorOptInArgs)

    private fun onCoinholderPollingMessageClick() = viewModelScope.launch { navigateToVoting() }

    private fun onEnableCurrencyConversionClick() = navigationRouter.forward(ExchangeRateOptInArgs)

    private fun onWalletDisconnectedMessageClick() =
        navigationRouter.forward(WalletDisconnectedInfo)

    private fun onWalletBackupMessageClick() = navigationRouter.forward(SeedBackupInfo)

    private fun onWalletBackupMessageButtonClick() =
        navigationRouter.forward(WalletBackupDetail(false))

    private fun onWalletErrorMessageClick(homeMessageData: HomeMessageData.Error) =
        navigateToError(ErrorArgs.SyncError(homeMessageData.synchronizerError))
}
