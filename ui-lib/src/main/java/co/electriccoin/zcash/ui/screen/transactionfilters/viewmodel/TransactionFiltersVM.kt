package co.electriccoin.zcash.ui.screen.transactionfilters.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.BOOKMARKED
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.MEMOS
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.NOTES
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.PENDING
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.RECEIVED
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.SENT
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.SWAP
import co.electriccoin.zcash.ui.common.repository.TransactionFilter.UNREAD
import co.electriccoin.zcash.ui.common.usecase.ApplyTransactionFiltersUseCase
import co.electriccoin.zcash.ui.common.usecase.GetTransactionFiltersUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFilterState
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFiltersState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update

internal class TransactionFiltersVM(
    private val navigationRouter: NavigationRouter,
    getTransactionFilters: GetTransactionFiltersUseCase,
    private val applyTransactionFilters: ApplyTransactionFiltersUseCase,
) : ViewModel() {
    private val selectedFilters = MutableStateFlow(getTransactionFilters())

    val state: StateFlow<TransactionFiltersState?> =
        selectedFilters
            .map { current ->
                TransactionFiltersState(
                    filters = filterChoices(current, ::onTransactionFilterClicked),
                    onBack = ::onBack,
                    primaryButton =
                        ButtonState(
                            text = stringRes(R.string.filter_apply),
                            onClick = ::onApplyTransactionFiltersClick,
                        ),
                    secondaryButton =
                        ButtonState(
                            text = stringRes(R.string.filter_reset),
                            onClick = ::onResetTransactionFiltersClick,
                        ),
                )
            }.stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
                initialValue = null
            )

    private fun onTransactionFilterClicked(filter: TransactionFilter) =
        selectedFilters.update { if (it.contains(filter)) it - filter else it + filter }

    private fun onBack() = navigationRouter.back()

    private fun onApplyTransactionFiltersClick() = applyTransactionFilters(selectedFilters.value)

    private fun onResetTransactionFiltersClick() = selectedFilters.update { emptyList() }
}

internal fun filterChoices(
    selected: List<TransactionFilter>,
    onToggle: (TransactionFilter) -> Unit,
) = TransactionFilter.entries.map { filter ->
    val label = when (filter) {
        SENT -> R.string.filter_sent
        RECEIVED -> R.string.filter_received
        MEMOS -> R.string.filter_memos
        UNREAD -> R.string.transaction_filters_unread
        BOOKMARKED -> R.string.filter_bookmarked
        NOTES -> R.string.filter_notes
        SWAP -> R.string.swapAndPay_swap
        PENDING -> R.string.transactionHistory_pending
    }
    TransactionFilterState(
        text = stringRes(label),
        isSelected = filter in selected,
        onClick = { onToggle(filter) },
    )
}
