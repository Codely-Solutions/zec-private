package co.electriccoin.zcash.ui.screen.transactionhistory

import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.util.Itemizable
import co.electriccoin.zcash.ui.design.util.StringResource
import java.util.UUID

sealed interface ActivityHistoryState {
    val onBack: () -> Unit
    val filterButton: IconButtonState
    val retryMemoSearch: (() -> Unit)? get() = null
    val retryHistory: (() -> Unit)? get() = null

    data class Loading(
        override val onBack: () -> Unit,
        override val filterButton: IconButtonState
    ) : ActivityHistoryState

    data class Empty(
        override val onBack: () -> Unit,
        override val filterButton: IconButtonState,
        val onClear: () -> Unit,
        val searchPending: Boolean = false,
        val searchRestricted: Boolean = false,
        override val retryMemoSearch: (() -> Unit)? = null,
        override val retryHistory: (() -> Unit)? = null,
    ) : ActivityHistoryState

    data class Data(
        override val onBack: () -> Unit,
        override val filterButton: IconButtonState,
        val items: List<ActivityHistoryItem>,
        val filtersId: String = UUID.randomUUID().toString(),
        val searchPending: Boolean = false,
        override val retryMemoSearch: (() -> Unit)? = null,
        override val retryHistory: (() -> Unit)? = null,
    ) : ActivityHistoryState
}

sealed interface ActivityHistoryItem {
    data class Header(
        val title: StringResource,
        override val key: Any = UUID.randomUUID()
    ) : ActivityHistoryItem,
        Itemizable {
        override val contentType = "Transaction Header"
    }

    data class Activity(
        val state: ActivityState
    ) : ActivityHistoryItem
}
