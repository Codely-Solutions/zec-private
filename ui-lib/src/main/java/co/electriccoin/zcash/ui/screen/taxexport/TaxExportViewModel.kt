package co.electriccoin.zcash.ui.screen.taxexport

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.TransactionHistoryNotSyncedException
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class TaxExportViewModel(
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val exportTax: ExportTaxUseCase,
    private val navigationRouter: NavigationRouter,
    private val appAccessSession: AppAccessSession,
    private val walletWriteAccess: WalletWriteAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    private val exporting = MutableStateFlow(false)
    private val exportError = MutableStateFlow<StringResource?>(null)
    private var exportJob: Job? = null
    private var leaving = false
    private class Selection(val account: WalletAccount?)

    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }

    private val selectedAccount = getSelectedWalletAccount.observe()
        .distinctUntilChangedBy { it?.sdkAccount?.accountUuid }
        .map(::Selection)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val activeEntry = if (sourceEntryId == null) flowOf(null) else navigationRouter.activeEntry
    private val exportOwner = combine(walletWriteAccess.version, activeEntry, ::Pair)

    val state: StateFlow<TaxExportState> =
        combine(selectedAccount, exporting, exportError, appAccessSession.grant, exportOwner) {
                selection, loading, error, grant, (token, visit) ->
            createState(selection?.account, loading, error, visit) {
                selectedAccount.value === selection && appAccessSession.permits(grant) &&
                    walletWriteAccess.permits(token)
            }
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = createState(null, visit = sourceEntryId?.let { navigationRouter.activeEntry.value })
            )

    private fun createState(
        selectedAccount: WalletAccount?,
        loading: Boolean = false,
        error: StringResource? = null,
        visit: ActiveNavigationEntry? = null,
        isAllowed: () -> Boolean = { false },
    ): TaxExportState {
        val isOriginalVisit = {
            sourceEntryId == null ||
                visit?.id == sourceEntryId && navigationRouter.isAtActivation(visit, continuousForeground = true)
        }
        val canStart = { isAllowed() && isOriginalVisit() }
        return TaxExportState(
            exportButton =
                ButtonState(
                    text = stringRes(R.string.taxExport_download),
                    hapticFeedbackType = HapticFeedbackType.Confirm,
                    isEnabled = !loading && selectedAccount != null && canStart(),
                    isLoading = loading,
                    onClick = { if (canStart()) selectedAccount?.let { onExportClick(it, isAllowed) } }
                ),
            onBack = { onBack(isOriginalVisit) },
            error = error,
            text =
                stringRes(
                    R.string.taxExport_desc,
                    when (selectedAccount) {
                        is KeystoneAccount -> stringRes(R.string.accounts_keystone)
                        is LedgerAccount -> stringRes(R.string.accounts_ledger)
                        is ViewOnlyAccount -> selectedAccount.name
                        else -> stringRes(R.string.accounts_zashi)
                    }
                )
        )
    }

    private fun onExportClick(selectedAccount: WalletAccount, isAllowed: () -> Boolean) {
        if (leaving || !isAllowed() || !exporting.compareAndSet(expect = false, update = true)) return
        exportError.value = null
        exportJob = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                exportTax(selectedAccount, sourceEntryId, isAllowed)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: TransactionHistoryNotSyncedException) {
                exportError.value = stringRes(R.string.taxExport_syncRequired)
            } catch (_: Exception) {
                exportError.value = stringRes(R.string.taxExport_error)
            } finally {
                exporting.value = false
            }
        }
    }

    private fun onBack(isOriginalVisit: () -> Boolean) {
        if (leaving || !isOriginalVisit()) return
        leaving = true
        exportJob?.cancel()
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            leaving = navigationRouter.commitFrom(sourceEntryId, isOriginalVisit) { NavigationCommand.Back }
        }
    }
}
