package co.electriccoin.zcash.ui.screen.taxexport

import co.electriccoin.zcash.ui.common.usecase.MissingExportFee
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.SavedStateHandle
import cash.z.ecc.android.sdk.model.AccountUuid
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.navigateFromVisit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.launch

class TaxExportViewModel(
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val savedState: SavedStateHandle,
    private val exportTax: ExportTaxUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    internal enum class Progress { READY, BUSY, FAILED, MISSING_FEE, SHARED }

    val accounts = getSelectedWalletAccount.observe()
    private val status = MutableStateFlow(
        if (savedState.get<Boolean>(SHARED) == true) Progress.SHARED else Progress.READY
    )
    internal val progress = status.asStateFlow()
    private var missingFeeOwner: AccountUuid? = null
    private var request: Job? = null

    internal fun createState(
        selectedAccount: WalletAccount?,
        progress: Progress,
        entryId: String,
        capture: () -> (() -> Boolean),
    ) =
        TaxExportState(
            exportButton =
                ButtonState(
                    text = stringRes(R.string.taxExport_download),
                    hapticFeedbackType = HapticFeedbackType.Confirm,
                    isEnabled = selectedAccount != null && progress != Progress.BUSY &&
                        progress != Progress.SHARED,
                    isLoading = progress == Progress.BUSY,
                    onClick = { selectedAccount?.let { start(it, capture()) } }
                ),
            failed = progress == Progress.FAILED,
            missingFee = progress == Progress.MISSING_FEE && selectedAccount != null &&
                selectedAccount.sdkAccount.accountUuid == missingFeeOwner,
            onBack = {
                val current = capture()
                if (current()) {
                    request?.cancel()
                    navigationRouter.navigateFromVisit(entryId, current) { NavigationCommand.Back }
                }
            },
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

    @Suppress("TooGenericExceptionCaught")
    private fun start(account: WalletAccount, current: () -> Boolean) {
        if (!current() || request?.isActive == true || status.value == Progress.SHARED) return
        status.value = Progress.BUSY
        request = viewModelScope.launch {
            try {
                withTimeoutOrNull(EXPORT_TIMEOUT_MS) {
                    exportTax(account, onShared = {
                        savedState[SHARED] = true
                        status.value = Progress.SHARED
                    }, ownsVisit = current)
                }
                if (status.value != Progress.SHARED && current()) status.value = Progress.FAILED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: MissingExportFee) {
                if (current()) {
                    missingFeeOwner = account.sdkAccount.accountUuid
                    status.value = Progress.MISSING_FEE
                }
            } catch (_: Exception) {
                if (status.value != Progress.SHARED) status.value = Progress.FAILED
            } finally {
                if (status.value == Progress.BUSY) status.value = Progress.READY
            }
        }
    }

    private companion object {
        const val SHARED = "tax_handed_off"
        const val EXPORT_TIMEOUT_MS = 30_000L
    }
}
