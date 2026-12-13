package co.electriccoin.zcash.ui.screen.swap.detail.support

import androidx.lifecycle.ViewModel
import cash.z.ecc.android.sdk.model.AccountUuid
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.provider.runCatchingRecoverable
import co.electriccoin.zcash.ui.common.repository.MetadataRepository
import co.electriccoin.zcash.ui.common.repository.TransactionSwapMetadata
import co.electriccoin.zcash.ui.common.usecase.GetReloadableSwapQuoteUseCase
import co.electriccoin.zcash.ui.common.usecase.SendEmailUseCase
import co.electriccoin.zcash.ui.common.usecase.ShowErrorUseCase
import co.electriccoin.zcash.ui.common.usecase.SwapData
import co.electriccoin.zcash.ui.common.usecase.SwapQuoteStatusData
import co.electriccoin.zcash.ui.common.usecase.UnavailableReload
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.swap.SwapReportHandoff
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class SwapSupportVM(
    args: SwapSupportArgs,
    sourceEntryId: String,
    getReloadableSwapQuote: GetReloadableSwapQuoteUseCase,
    navigationRouter: NavigationRouter,
    private val sendEmailUseCase: SendEmailUseCase,
    private val metadataRepository: MetadataRepository,
    private val appAccessSession: AppAccessSession,
    private val accountDataSource: AccountDataSource,
    private val walletWriteAccess: WalletWriteAccess,
    private val showError: ShowErrorUseCase,
) : ViewModel() {
    private val reportHandoff = SwapReportHandoff(navigationRouter, sourceEntryId)

    private class Selection(val account: AccountUuid?)

    private val selectedAccount = accountDataSource.selectedAccount
        .map { it?.sdkAccount?.accountUuid }
        .distinctUntilChanged()
        .map(::Selection)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val swap = args.accountKeyId?.let { getReloadableSwapQuote.observe(args.depositAddress, it) }
        ?: flowOf(SwapData(SwapQuoteStatusData(isLoading = false), UnavailableReload))

    val state: StateFlow<SwapSupportState?> =
        combine(swap, appAccessSession.grant, selectedAccount, navigationRouter.activeEntry) {
                swapData, grant, selection, visit ->
                val saved = swapData.savedMetadata
                val token = saved?.walletWriteToken
                val owner = saved?.ownerAccount?.sdkAccount?.accountUuid
                val isAllowed = {
                    token != null && owner != null && owner.toStorageKeyId() == args.accountKeyId &&
                        selection?.account == owner && selectedAccount.value === selection &&
                        walletWriteAccess.permits(token) && appAccessSession.permits(grant)
                }
                val canShare = reportHandoff.capture(visit, isAllowed)
                SwapSupportState(
                    title = stringRes(R.string.reportSwap_title),
                    message = stringRes(R.string.reportSwap_msg),
                    reportIssueButton =
                        ButtonState(
                            text = stringRes(R.string.reportSwap_report),
                            isEnabled = canShare(),
                            onClick = { onReportIssue(swapData, canShare) }
                        ),
                    onBack = ::onBack,
                    shareQuoteButton = saved
                        ?.takeIf { it.signedQuoteEvidence != null && grant != null }
                        ?.let { saved ->
                            ButtonState(
                                text = stringRes(R.string.reportSwap_shareQuote),
                                style = ButtonStyle.SECONDARY,
                                isEnabled = canShare(),
                                onClick = { onShareOriginalQuote(saved, canShare) },
                            )
                        }
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    override fun onCleared() {
        reportHandoff.clear()
        super.onCleared()
    }

    private fun onBack() = reportHandoff.dismiss()

    private fun onReportIssue(swapData: SwapData, canShare: () -> Boolean) {
        viewModelScope.launch {
            val isAllowed = confirmShare(swapData.savedMetadata, canShare) ?: return@launch
            if (sendEmailUseCase(swapData, isAllowed) && isAllowed()) onBack()
        }
    }

    private fun onShareOriginalQuote(expected: TransactionSwapMetadata, canShare: () -> Boolean) {
        val owner = expected.ownerAccount?.sdkAccount?.accountUuid ?: return
        viewModelScope.launch {
            val isAllowed = confirmShare(expected, canShare) ?: return@launch
            val evidence = runCatchingRecoverable {
                metadataRepository.reloadSwapMetadata(expected)?.signedQuoteEvidence
            }.getOrNull() ?: return@launch
            if (!isAllowed()) return@launch
            val selected = runCatchingRecoverable {
                metadataRepository.getSwapMetadata(
                    expected.depositAddress, expected.ownerAccount, expected.walletWriteToken,
                )
            }.getOrNull() ?: return@launch
            if (selected.ownerAccount?.sdkAccount?.accountUuid != owner ||
                selected.walletWriteToken != expected.walletWriteToken || selected.signedQuoteEvidence != evidence
            ) return@launch
            sendEmailUseCase.shareOriginalQuote(evidence, isAllowed)
        }
    }

    private suspend fun confirmShare(
        saved: TransactionSwapMetadata?,
        canShare: () -> Boolean,
    ): (() -> Boolean)? {
        val owner = saved?.ownerAccount?.takeIf { canShare() } ?: return null
        val selection = accountDataSource.confirmSelection(owner)
        if (selection == null && canShare()) showError(stringRes(R.string.reportSwap_accountUnavailable))
        return selection?.let {
            val isAllowed = { canShare() && it.canOperate() }
            isAllowed.takeIf { it() }
        }
    }
}
