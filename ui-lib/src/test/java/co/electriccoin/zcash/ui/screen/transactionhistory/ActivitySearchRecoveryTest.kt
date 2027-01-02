package co.electriccoin.zcash.ui.screen.transactionhistory

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.screen.home.ScanInfo
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ResetTransactionFiltersUseCase
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFilterChip
import co.electriccoin.zcash.ui.screen.transactionfilters.viewmodel.filterChoices
import co.electriccoin.zcash.ui.screen.transactionhistory.widget.ActivityWidgetState
import co.electriccoin.zcash.ui.screen.transactionhistory.widget.createActivityWidgets
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp")
class ActivitySearchRecoveryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun incompleteHomeHistoryShowsReloadInsteadOfAnEmptyWallet() {
        var retries = 0
        val state = ActivityWidgetState.Empty(null, null, false, retryHistory = { retries++ })
        compose.setContent {
            ZcashTheme { LazyColumn { createActivityWidgets(state) } }
        }
        compose.onNodeWithText("Some activity couldn’t load").assertExists()
        compose.onNodeWithText("History incomplete · Reload").performScrollTo().performClick()
        assertEquals(1, retries)
    }

    @Test
    fun incompleteActivityOffersReloadWithoutClearingTheSearch() {
        val partial = mutableStateOf(true)
        compose.setContent {
            val button = IconButtonState(icon = R.drawable.ic_transaction_filters, onClick = {})
            val reload: (() -> Unit)? = if (partial.value) ({ partial.value = false }) else null
            ZcashTheme {
                ActivityHistoryView(
                    state = ActivityHistoryState.Empty({}, button, {}, retryHistory = reload),
                    search = TextFieldState(stringRes("BTC"), onValueChange = {}),
                    mainAppBarState = null,
                )
            }
        }
        compose.onNodeWithText("Some activity couldn’t load").assertExists()
        compose.onNodeWithText("History incomplete · Reload").performClick()
        compose.onNodeWithText("History incomplete · Reload").assertDoesNotExist()
        compose.onNodeWithText("BTC").assertExists()
    }

    @Test
    fun slowSearchKeepsTheCurrentResultsAndRemovesTheNoticeWhenComplete() {
        val pending = mutableStateOf(true)
        val scan = mutableStateOf(ScanInfo.WAITING)
        val heading = ActivityHistoryItem.Header(stringRes("Today"))
        compose.setContent {
            val button = IconButtonState(icon = R.drawable.ic_transaction_filters, onClick = {})
            ZcashTheme {
                ActivityHistoryView(
                    state = ActivityHistoryState.Data({}, button, listOf(heading), searchPending = pending.value),
                    syncStatus = activitySyncLabel(scan.value),
                    search = TextFieldState(stringRes("BTC"), onValueChange = {}),
                    mainAppBarState = null,
                )
            }
        }
        compose.onNodeWithText("Checking sync…").assertIsDisplayed()
        compose.runOnIdle { scan.value = ScanInfo.OFFLINE }
        compose.onNodeWithText("Offline").assertIsDisplayed()
        compose.runOnIdle { scan.value = ScanInfo.ERROR }
        compose.onNodeWithText("Sync error").assertIsDisplayed()
        compose.runOnIdle { scan.value = ScanInfo.SYNC }
        compose.onNodeWithText("Syncing…").assertIsDisplayed()
        compose.runOnIdle { scan.value = ScanInfo.COMPLETE }
        compose.onNodeWithText("Wallet synced").assertIsDisplayed()
        val notice = compose.onNodeWithText("More results may appear", substring = true)
        notice.assertIsDisplayed()
        compose.onNodeWithText("BTC").assertIsDisplayed()
        compose.runOnIdle { pending.value = false }
        notice.assertDoesNotExist()
        compose.onNodeWithText("BTC").assertIsDisplayed()
    }

    @Test
    fun pendingChipExposesSelectionOnTheControlThatTogglesIt() {
        val selection = mutableStateOf(emptyList<TransactionFilter>())
        compose.setContent {
            val choices = filterChoices(selection.value) {
                selection.value = if (it in selection.value) emptyList() else listOf(it)
            }
            ZcashTheme { TransactionFilterChip(choices[TransactionFilter.PENDING.ordinal]) }
        }
        val pending = compose.onNodeWithText("Pending")
        pending.assertIsNotSelected().performClick()
        pending.assertIsSelected().performClick()
        pending.assertIsNotSelected()
    }

    @Test
    fun everyFilterHasOneChoiceAndTogglesItsOwnValue() {
        val selected = listOf(TransactionFilter.PENDING, TransactionFilter.SWAP)
        val toggled = mutableListOf<TransactionFilter>()
        val choices = filterChoices(selected) { toggled += it }
        assertEquals(TransactionFilter.entries.size, choices.map { it.text }.distinct().size)
        choices.forEach { it.onClick() }
        assertEquals(TransactionFilter.entries.toList(), toggled)
        assertEquals(selected.toSet(), toggled.filterIndexed { i, _ -> choices[i].isSelected }.toSet())
        assertEquals(stringRes(R.string.transactionHistory_pending), choices[TransactionFilter.PENDING.ordinal].text)
    }

    @Test
    fun failedMemoSearchOffersRetryInsteadOfClaimingNoResults() {
        var retries = 0
        compose.setContent {
            val button = IconButtonState(icon = R.drawable.ic_transaction_filters, onClick = {})
            ZcashTheme {
                ActivityHistoryView(
                    state = ActivityHistoryState.Empty({}, button, {}, retryMemoSearch = { retries++ }),
                    search = TextFieldState(stringRes("invoice")) {},
                    mainAppBarState = null,
                )
            }
        }
        compose.onNodeWithText("Search incomplete").assertExists()
        compose.onNodeWithText("Couldn’t check memos. You can retry without changing your search.").assertExists()
        compose.onNodeWithText("Try searching memos again").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun resetClearsSearchAndFiltersAndShowsTheUnfilteredEmptyState() {
        val repository = TransactionFilterRepositoryImpl()
        repository.apply(listOf(TransactionFilter.SWAP))
        val restricted = mutableStateOf(false)
        repository.applyFulltext(" BT ")
        val reset = ResetTransactionFiltersUseCase(repository)
        compose.setContent {
            val query by repository.fulltextFilter.collectAsState()
            val filters by repository.filters.collectAsState()
            val button = IconButtonState(
                icon = R.drawable.ic_transaction_filters,
                badge = stringRes("1").takeIf { filters.isNotEmpty() },
                onClick = {},
            )
            ZcashTheme {
                ActivityHistoryView(
                    state = ActivityHistoryState.Empty(
                        {}, button, reset::invoke, searchPending = query == "BTC", searchRestricted = restricted.value
                    ),
                    search = TextFieldState(stringRes(query.orEmpty()), onValueChange = repository::applyFulltext),
                    mainAppBarState = null,
                )
            }
        }
        val hint = compose.onNodeWithText("Enter at least 3 characters to search.")
        hint.assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear search").performClick()
        hint.assertDoesNotExist()
        assertEquals("", repository.fulltextFilter.value)
        assertEquals(listOf(TransactionFilter.SWAP), repository.filters.value)
        compose.runOnIdle { repository.applyFulltext("BTC") }
        hint.assertDoesNotExist()
        compose.onNodeWithText("Search incomplete").assertExists()
        compose.onNodeWithText("deposit address", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Try searching memos again").assertDoesNotExist()
        compose.onNodeWithText("Clear search and filters").performScrollTo().performClick()
        compose.onNodeWithText("No activity yet").assertIsDisplayed()
        compose.onNodeWithText("BTC").assertDoesNotExist()
        assertNull(repository.fulltextFilter.value)
        assertTrue(repository.filters.value.isEmpty())
        compose.runOnIdle { repository.applyFulltext("memo") }
        compose.onNodeWithText("deposit address", substring = true).assertExists()
        compose.onNodeWithText("full transaction ID", substring = true).assertExists()
        compose.onNodeWithText("With balances hidden", substring = true).assertDoesNotExist()
        compose.runOnIdle { restricted.value = true }
        compose.onNodeWithText("search skips amounts", substring = true).assertExists()
        compose.onNodeWithText("refund addresses", substring = true).assertExists()
        compose.onNodeWithText("full transaction ID", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Clear search and filters").assertExists()
    }
}
