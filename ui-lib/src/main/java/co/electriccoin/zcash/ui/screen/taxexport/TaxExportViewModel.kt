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
    internal sealed interface Progress {
        data object READY : Progress
        data object BUSY : Progress
        data object FAILED : Progress
        data object SHARED : Progress

        // A retry can produce the same warning before Compose sees BUSY. Each result owns its own action.
        class Issue(val owner: AccountUuid, val year: Int, val message: Int, val allowPartial: Boolean) : Progress
    }

    val accounts = getSelectedWalletAccount.observe()
    private val status = MutableStateFlow<Progress>(
        if (savedState.get<Boolean>(SHARED) == true) Progress.SHARED else Progress.READY
    )
    internal val progress = status.asStateFlow()
    private val years get() = exportYears
    private val previousYear = (years.last - 1).coerceAtLeast(years.first)
    internal val selectedYear = savedState.getStateFlow(YEAR, previousYear)

    init {
        if (selectedYear.value !in years) savedState[YEAR] = previousYear
    }

    private var request: Job? = null

    internal fun createState(
        selectedAccount: WalletAccount?,
        progress: Progress,
        entryId: String,
        year: Int = selectedYear.value,
        capture: () -> (() -> Boolean),
    ): TaxExportState {
        val issue = (progress as? Progress.Issue)?.takeIf {
            it.year == year && it.owner == selectedAccount?.sdkAccount?.accountUuid
        }
        return TaxExportState(
            partialButton = partialAction(selectedAccount, issue, capture),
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
            error = when {
                progress == Progress.FAILED -> stringRes(R.string.taxExport_failed)
                issue != null -> stringRes(issue.message)
                else -> null
            },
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
    }

    private fun partialAction(
        account: WalletAccount?,
        issue: Progress.Issue?,
        capture: () -> (() -> Boolean),
    ): ButtonState? {
        if (issue?.allowPartial != true || account == null) return null
        return ButtonState(
            text = stringRes(R.string.taxExport_partial),
            style = ButtonStyle.SECONDARY,
            onClick = {
                if (status.value === issue && issue.year == selectedYear.value) {
                    start(account, issue.year, capture(), allowIncomplete = true)
                }
            },
        )
    }

    private fun selectYear(year: Int, next: Int, capture: () -> (() -> Boolean)) {
        if (year != selectedYear.value || next == year || next !in years) return
        if (status.value == Progress.BUSY || status.value == Progress.SHARED || !capture()()) return
        savedState[YEAR] = next
        status.value = Progress.READY
    }

    @Suppress("TooGenericExceptionCaught")
    private fun start(account: WalletAccount, year: Int, current: () -> Boolean, allowIncomplete: Boolean = false) {
        if (!current() || request?.isActive == true || status.value == Progress.SHARED) return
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
                    status.value = failure(error, account, year)
                }
            } finally {
                if (status.value == Progress.BUSY) status.value = Progress.READY
            }
        }
    }

    private fun failure(error: Exception, account: WalletAccount, year: Int): Progress {
        val message = when (error) {
            is IncompleteHistory -> R.string.taxExport_incomplete
            is EmptyExportYear -> R.string.taxExport_emptyYear
            is MissingExportFee -> R.string.taxExport_missingFee
            is MissingExportDate -> R.string.taxExport_missingDate
            else -> return Progress.FAILED
        }
        return Progress.Issue(account.sdkAccount.accountUuid, year, message, error is IncompleteHistory)
    }

    private companion object {
        const val YEAR = "tax_export_year"
        const val SHARED = "tax_handed_off"
        const val EXPORT_TIMEOUT_MS = 30_000L
    }
}
