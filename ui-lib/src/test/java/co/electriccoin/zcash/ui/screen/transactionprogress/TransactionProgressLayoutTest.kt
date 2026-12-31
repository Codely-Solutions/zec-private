package co.electriccoin.zcash.ui.screen.transactionprogress

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.performScrollTo
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import co.electriccoin.zcash.ui.common.model.SubmitResult
import kotlin.test.assertEquals
import androidx.compose.ui.test.assertIsDisplayed
import co.electriccoin.zcash.ui.common.datasource.MigrationSweepTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.TransactionProposal
import co.electriccoin.zcash.ui.common.datasource.RegularTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.SendTransactionProposal
import co.electriccoin.zcash.ui.common.datasource.Zip321TransactionProposal
import io.mockk.every
import io.mockk.mockk
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-w360dp-h780dp")
class TransactionProgressLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun incompletePaymentKeepsActivityPrimary() = checkPartial(
        "Submission incomplete", "Your wallet may still send this payment.",
        "Copy transaction IDs", "Share diagnostics", "Open Activity",
    )

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun incompletePaymentScrollsToAllIdsAtLargeType() = checkPartial(
        "Envío incompleto", "La billetera aún podría enviar este pago.",
        "Copiar IDs de transacción", "Compartir diagnóstico", "Ver actividad",
    )

    private fun checkPartial(
        title: String,
        warning: String,
        copy: String,
        report: String,
        activity: String,
    ) {
        val actions = mutableListOf<String>()
        val ids = List(5) { it.toString().repeat(64) }
        val state = incompletePaymentProgress(
            SubmitResult.Partial(ids, List(ids.size) { "not attempted" }),
            bound = true,
            close = { actions += activity },
            copy = { actions += copy },
            report = co.electriccoin.zcash.ui.screen.error.ReportStatus.READY.button { actions += report },
        )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.3f)) {
                ZcashTheme { TransactionProgressView(state) }
            }
        }
        compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(warning, substring = true).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(ids.last()).performScrollTo().assertIsDisplayed()
        compose.onNodeWithText(copy, ignoreCase = true).performScrollTo().assertIsDisplayed().performClick()
        compose.onNodeWithText(report, ignoreCase = true).assertIsDisplayed().performClick()
        compose.onNodeWithText(activity, ignoreCase = true).assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(listOf(copy, report, activity), actions) }
    }

    @Test
    fun shieldingAwaitsConfirmation() = checkSubmission(
        mockk<ShieldTransactionProposal>(),
        "Submitted",
        "Your ZEC becomes shielded once the network confirms the transaction.",
    )

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun migrationAwaitsConfirmationInSpanish() = checkSubmission(
        mockk<MigrationSweepTransactionProposal>(),
        "Enviada",
        "Tus ZEC pasarán a Ironwood cuando la red confirme la transferencia.",
    )

    @Test
    fun ordinarySendDoesNotClaimConfirmation() {
        val payment = mockk<RegularTransactionProposal> { every { destination.address } returns "u1fixture" }
        checkSubmission(payment, "Submitted", "The network still needs to confirm your payment to")
        compose.onNodeWithText("u1fixture", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "es-w320dp-h640dp")
    fun paymentLinkAwaitsConfirmationInSpanish() {
        val payment = mockk<Zip321TransactionProposal> { every { destination.address } returns "u1fixture" }
        checkSubmission(payment, "Enviada", "La red aún debe confirmar tu pago a")
        compose.onNodeWithText("u1fixture", substring = true).assertIsDisplayed()
    }

    private fun checkSubmission(proposal: TransactionProposal, title: String, message: String) {
        val shown = unavailablePaymentProgress {}.copy(
            background = TransactionProgressState.Background.SUCCESS,
            title = submissionTitle(proposal),
            subtitle = createSuccessSubtitle(proposal),
        )
        compose.setContent { ZcashTheme { TransactionProgressView(shown) } }
        compose.onNodeWithText(title).assertIsDisplayed()
        compose.onNodeWithText(message, substring = proposal is SendTransactionProposal).assertIsDisplayed()
    }

    @Test
    fun unavailablePaymentRemovesIdsAndTheirHeadingButKeepsActivity() {
        var opened = false
        val unavailable = unavailablePaymentProgress { opened = true }
        val state = mutableStateOf(unavailable.copy(transactionIds = listOf(stringRes("fixture-id"))))
        compose.setContent { ZcashTheme { TransactionProgressView(state.value) } }
        compose.onNodeWithText("Transaction IDs").assertExists()
        compose.onNodeWithText("fixture-id").assertExists()

        compose.runOnIdle { state.value = unavailable }
        compose.onNodeWithText("fixture-id").assertDoesNotExist()
        compose.onNodeWithText("Transaction IDs").assertDoesNotExist()
        compose.onNodeWithText("Open Activity", ignoreCase = true).performClick()
        compose.runOnIdle { assertTrue(opened) }
    }
}
