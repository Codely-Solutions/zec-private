package co.electriccoin.zcash.ui.screen.transactiondetail

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportState
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportView
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByTransactionId
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.test.Test
import kotlin.test.assertEquals

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TransactionExplorerLinksTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun wholeRowOpensExplorerWithoutDisplayingIdOrCopyAction() {
        var opens = 0
        showLinks(listOf(TransactionExplorerLink(stringRes("ZEC deposit"), TRANSACTION_ID, { opens++ })))

        compose.onNodeWithText("View ZEC deposit").performClick()
        compose.runOnIdle { assertEquals(1, opens) }
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)
        compose.onNodeWithText(TRANSACTION_ID, useUnmergedTree = true).assertDoesNotExist()
        val abbreviatedId = stringResByTransactionId(TRANSACTION_ID, abbreviated = true)
            .getString(RuntimeEnvironment.getApplication())
        compose.onNodeWithText(abbreviatedId, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Copy ZEC deposit ID", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Open ZEC deposit in explorer", useUnmergedTree = true)
            .assertDoesNotExist()
    }

    @Test
    fun maskingAnOpenReceiptRemovesExplorerAndCopyActionsUntilRevealed() {
        var opens = 0
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val links = listOf(TransactionExplorerLink(stringRes("Bitcoin payment"), TRANSACTION_ID, { opens++ }, {}))
        compose.setContent {
            ZcashTheme(balancesAvailable = visible.value) {
                androidx.compose.foundation.layout.Column {
                    SwapTransactionIds(links)
                    TransactionExplorerLinks(links)
                }
            }
        }
        val notice = compose.onNodeWithText("Your browser sends", substring = true)
        notice.assertExists()
        compose.onNodeWithText("View Bitcoin payment").assertExists()
        compose.runOnIdle { visible.value = false }
        notice.assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
        compose.onNodeWithText(TRANSACTION_ID).assertDoesNotExist()
        compose.runOnIdle { visible.value = true }
        compose.onNodeWithText("View Bitcoin payment").performClick()
        compose.runOnIdle { assertEquals(1, opens) }
    }

    @Test
    fun multipleIdsInSameLegAreNumberedAndDuplicatesAreExcluded() {
        var firstOpens = 0
        var secondOpens = 0
        var duplicateOpens = 0
        showLinks(
            listOf(
                TransactionExplorerLink(stringRes("Bitcoin payment"), TRANSACTION_ID, { firstOpens++ }),
                TransactionExplorerLink(stringRes("Bitcoin payment"), SECOND_TRANSACTION_ID, { secondOpens++ }),
                TransactionExplorerLink(stringRes("Bitcoin payment"), TRANSACTION_ID, { duplicateOpens++ }),
            )
        )

        compose.onNodeWithText("View Bitcoin payment 1").assertExists()
        compose.onNodeWithText("View Bitcoin payment 2").performClick()
        compose.onNodeWithText("View Bitcoin payment 3").assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(2)
        compose.runOnIdle {
            assertEquals(0, firstOpens)
            assertEquals(1, secondOpens)
            assertEquals(0, duplicateOpens)
        }
    }

    @Test
    fun unsupportedExplorerHasNoNavigationRowOrAction() {
        showLinks(listOf(TransactionExplorerLink(stringRes("ZEC deposit"), TRANSACTION_ID, null)))

        compose.onNodeWithText("Your browser sends", substring = true).assertDoesNotExist()
        compose.onNodeWithText("View ZEC deposit").assertDoesNotExist()
        compose.onNodeWithText("ZEC deposit").assertDoesNotExist()
        compose.onNodeWithText(TRANSACTION_ID, useUnmergedTree = true).assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun bitcoinIdCanBeCheckedAndCopiedLocallyWithoutOpeningAnExplorer() {
        val copied = mutableListOf<String>()
        val router = io.mockk.mockk<co.electriccoin.zcash.ui.NavigationRouter>()
        val ids = listOf(TRANSACTION_ID, TRANSACTION_ID, "$TRANSACTION_ID/other")
        val label = stringRes("Bitcoin transaction")
        val links = explorerLinks("btc", ids, label, false, router) { id -> { copied.add(id) } }
        assertEquals(1, links.count { it.onOpen != null })
        assertEquals(1, links.count { it.onCopy != null })
        val unavailable = explorerLinks("btc", ids, label, true, router) { id -> { copied.add(id) } }
        assertEquals(0, unavailable.count { it.onOpen != null || it.onCopy != null })
        compose.setContent {
            ZcashTheme { androidx.compose.foundation.layout.Column { SwapTransactionIds(links) } }
        }
        compose.onNodeWithText(TRANSACTION_ID).performClick()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(1)
        compose.runOnIdle { assertEquals(listOf(TRANSACTION_ID), copied) }
        io.mockk.confirmVerified(router)
    }

    @Test
    fun unsupportedChainDetailsCopyOnlyTheSelectedIdAndNeverOpenALink() {
        val copied = mutableListOf<String>()
        val links = explorerLinks(
            "ltc", listOf(TRANSACTION_ID, SECOND_TRANSACTION_ID, TRANSACTION_ID, "bad-id"),
            stringRes("Litecoin payment"), false, io.mockk.mockk(),
        ) { id -> { copied.add(id) } }
        val visible = androidx.compose.runtime.mutableStateOf(true)
        compose.setContent {
            ZcashTheme(balancesAvailable = visible.value) {
                androidx.compose.foundation.layout.Column { SwapTransactionIds(links) }
            }
        }
        val second = compose.onNodeWithText("Copy Litecoin payment ID 2")
        second.assertExists()
        compose.runOnIdle { visible.value = false }
        second.assertDoesNotExist()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(0)
        compose.runOnIdle { visible.value = true }
        second.performClick()
        compose.onAllNodes(hasClickAction(), useUnmergedTree = true).assertCountEquals(2)
        compose.runOnIdle { assertEquals(listOf(SECOND_TRANSACTION_ID), copied) }
    }

    private fun showLinks(links: List<TransactionExplorerLink>) {
        compose.setContent {
            ZcashTheme {
                TransactionExplorerLinks(links)
            }
        }
    }

    @Test
    fun maskingSwapHelpKeepsOnlyTheBlankFormAvailable() {
        var copies = 0
        var launches = 0
        val visible = androidx.compose.runtime.mutableStateOf(true)
        val state = SwapSupportState(
            title = stringRes(R.string.reportSwap_title),
            message = stringRes(R.string.reportSwap_msg),
            failed = false,
            copyAddress = { copies++ },
            openSupport = { launches++ },
            reportIssueButton = ButtonState(text = stringRes("Share details"), onClick = {}),
            onBack = {},
        )
        compose.setContent {
            ZcashTheme(balancesAvailable = visible.value) { SwapSupportView(state) }
        }
        val context = RuntimeEnvironment.getApplication()
        val copy = compose.onNodeWithText(context.getString(R.string.swap_help_copy))
        val share = compose.onNodeWithText("Share details")
        copy.assertExists()
        share.assertExists()
        compose.runOnIdle { visible.value = false }
        copy.assertDoesNotExist()
        share.assertDoesNotExist()
        compose.onNodeWithText(context.getString(R.string.swap_help_hidden), substring = true).assertExists()
        compose.onNodeWithText(context.getString(R.string.swap_help_open)).performClick()
        compose.runOnIdle { visible.value = true }
        copy.performClick()
        share.assertExists()
        compose.runOnIdle {
            assertEquals(1, launches)
            assertEquals(1, copies)
        }
    }

    private companion object {
        const val TRANSACTION_ID = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"
        const val SECOND_TRANSACTION_ID = "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789"
    }
}
