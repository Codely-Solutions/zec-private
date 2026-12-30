package co.electriccoin.zcash.ui.screen.taxexport

import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.usecase.IncompleteHistory
import co.electriccoin.zcash.ui.common.usecase.EmptyExportYear
import co.electriccoin.zcash.ui.common.usecase.ExportTaxUseCase
import co.electriccoin.zcash.ui.common.usecase.GetSelectedWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.MissingExportDate
import co.electriccoin.zcash.ui.common.usecase.MissingExportFee
import co.electriccoin.zcash.ui.common.usecase.exportYears
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

class TaxExportViewModel(
    getSelectedWalletAccount: GetSelectedWalletAccountUseCase,
    private val savedState: SavedStateHandle,
    private val exportTax: ExportTaxUseCase,
    private val navigationRouter: NavigationRouter,
) : ViewModel() {
    internal enum class Progress { READY, BUSY, FAILED, EMPTY_YEAR, INCOMPLETE, MISSING_FEE, MISSING_DATE, SHARED }

    val accounts = getSelectedWalletAccount.observe()
    private val status = MutableStateFlow(
        if (savedState.get<Boolean>(SHARED) == true) Progress.SHARED else Progress.READY
    )
    internal val progress = status.asStateFlow()
    private val years get() = exportYears
    private val previousYear = (years.last - 1).coerceAtLeast(years.first)
    internal val selectedYear = savedState.getStateFlow(YEAR, previousYear)

    init {
        if (selectedYear.value !in years) savedState[YEAR] = previousYear
    }

    private var errorOwner: AccountUuid? = null
    private var request: Job? = null
    private var warning: Any? = null

    internal fun createState(
        selectedAccount: WalletAccount?,
        progress: Progress,
        entryId: String,
        year: Int = selectedYear.value,
        capture: () -> (() -> Boolean),
    ) =
        TaxExportState(
            partialButton = partialAction(selectedAccount, progress, year, capture),
            year = year,
            onYear = { next -> selectYear(year, next, capture) },
            exportButton =
                ButtonState(
                    text = stringRes(R.string.taxExport_download),
                    hapticFeedbackType = HapticFeedbackType.Confirm,
                    isEnabled = selectedAccount != null && progress != Progress.BUSY &&
                        progress != Progress.SHARED,
                    isLoading = progress == Progress.BUSY,
                    onClick = {
                        if (year == selectedYear.value) selectedAccount?.let { start(it, year, capture()) }
                    }
                ),
            error = errorMessage(progress, selectedAccount),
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

    private fun partialAction(
        account: WalletAccount?,
        progress: Progress,
        year: Int,
        capture: () -> (() -> Boolean),
    ): ButtonState? {
        val shown = warning ?: return null
        if (progress != Progress.INCOMPLETE || account == null) return null
        if (account.sdkAccount.accountUuid != errorOwner) return null
        return ButtonState(
            text = stringRes(R.string.taxExport_partial),
            style = ButtonStyle.SECONDARY,
            onClick = {
                if (warning === shown && status.value == Progress.INCOMPLETE && year == selectedYear.value) {
                    start(account, year, capture(), allowIncomplete = true)
                }
            },
        )
    }

    private fun selectYear(year: Int, next: Int, capture: () -> (() -> Boolean)) {
        if (year != selectedYear.value || next == year || next !in years) return
        if (status.value == Progress.BUSY || status.value == Progress.SHARED || !capture()()) return
        warning = null
        savedState[YEAR] = next
        status.value = Progress.READY
    }

    private fun errorMessage(progress: Progress, account: WalletAccount?) =
        when (progress) {
            Progress.FAILED -> stringRes(R.string.taxExport_failed)
            Progress.INCOMPLETE, Progress.EMPTY_YEAR, Progress.MISSING_DATE, Progress.MISSING_FEE ->
                if (account != null && account.sdkAccount.accountUuid == errorOwner) {
                    stringRes(
                        when (progress) {
                            Progress.INCOMPLETE -> R.string.taxExport_incomplete
                            Progress.EMPTY_YEAR -> R.string.taxExport_emptyYear
                            Progress.MISSING_DATE -> R.string.taxExport_missingDate
                            else -> R.string.taxExport_missingFee
                        }
                    )
                } else {
                    null
                }
            else -> null
        }

    @Suppress("TooGenericExceptionCaught")
    private fun start(account: WalletAccount, year: Int, current: () -> Boolean, allowIncomplete: Boolean = false) {
        if (!current() || request?.isActive == true || status.value == Progress.SHARED) return
        warning = null
        status.value = Progress.BUSY
        request = viewModelScope.launch {
            try {
                withTimeoutOrNull(EXPORT_TIMEOUT_MS) {
                    exportTax(account, year = year, allowIncomplete = allowIncomplete, onShared = {
                        savedState[SHARED] = true
                        status.value = Progress.SHARED
                    }, ownsVisit = current)
                }
                if (status.value != Progress.SHARED && current()) status.value = Progress.FAILED
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                if (status.value != Progress.SHARED && current()) {
                    status.value = failure(error, account)
                }
            } finally {
                if (status.value == Progress.BUSY) status.value = Progress.READY
            }
        }
    }

    private fun failure(error: Exception, account: WalletAccount): Progress {
        val result = when (error) {
            is IncompleteHistory -> Progress.INCOMPLETE
            is EmptyExportYear -> Progress.EMPTY_YEAR
            is MissingExportFee -> Progress.MISSING_FEE
            is MissingExportDate -> Progress.MISSING_DATE
            else -> return Progress.FAILED
        }
        warning = if (error is IncompleteHistory) Any() else null
        errorOwner = account.sdkAccount.accountUuid
        return result
    }

    private companion object {
        const val YEAR = "tax_export_year"
        const val SHARED = "tax_handed_off"
        const val EXPORT_TIMEOUT_MS = 30_000L
    }
}
