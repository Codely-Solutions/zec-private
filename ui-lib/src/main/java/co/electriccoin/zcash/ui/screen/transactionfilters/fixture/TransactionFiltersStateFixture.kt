package co.electriccoin.zcash.ui.screen.transactionfilters.fixture

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFiltersState
import co.electriccoin.zcash.ui.screen.transactionfilters.viewmodel.filterChoices

object TransactionFiltersStateFixture {
    fun new() = TransactionFiltersState(
        filters = filterChoices(listOf(TransactionFilter.SWAP, TransactionFilter.PENDING)) {},
        onBack = {},
        primaryButton = ButtonState(text = stringRes(R.string.filter_apply), onClick = {}),
        secondaryButton = ButtonState(text = stringRes(R.string.filter_reset), onClick = {}),
    )
}
