package co.electriccoin.zcash.ui.screen.transactionhistory

import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.TransactionFilter
import co.electriccoin.zcash.ui.common.repository.TransactionFilterRepositoryImpl
import co.electriccoin.zcash.ui.common.usecase.ResetTransactionFiltersUseCase
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rUS-w360dp-h640dp")
class ActivitySearchRecoveryTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun resetClearsSearchAndFiltersAndShowsTheUnfilteredEmptyState() {
        val repository = TransactionFilterRepositoryImpl()
        repository.apply(listOf(TransactionFilter.SWAP))
        repository.applyFulltext("BTC")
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
                    state = ActivityHistoryState.Empty({}, button, reset::invoke),
                    search = TextFieldState(stringRes(query.orEmpty()), onValueChange = repository::applyFulltext),
                    mainAppBarState = null,
                )
            }
        }
        compose.onNodeWithText("Clear search and filters").performScrollTo().performClick()
        compose.onNodeWithText("No activity yet").assertIsDisplayed()
        compose.onNodeWithText("BTC").assertDoesNotExist()
        assertNull(repository.fulltextFilter.value)
        assertTrue(repository.filters.value.isEmpty())
        compose.runOnIdle { repository.applyFulltext("memo") }
        compose.onNodeWithText("Clear search and filters").assertExists()
    }
}
