package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.LceContent
import co.electriccoin.zcash.ui.common.usecase.ErrorMapperUseCase
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/** A Ledger refusal has specific guidance even when the caller supplied a generic title. */
class LedgerErrorCopyTest {
    @Test
    fun theLceSheetOverridesWhateverTheCallSitePassed() {
        val mapper = ErrorMapperUseCase(sendEmail = mockk(relaxed = true), viewOnlyContent = mockk(relaxed = true))

        val state =
            mapper.mapToState(
                error = error(AccountOperationUnsupportedException.ledger()),
                title = stringRes(R.string.error_general_title),
                message = stringRes(R.string.error_general_title),
            )

        assertEquals(R.string.ledger_unsupported_title, state.state.title.resourceId())
        assertEquals(R.string.ledger_unsupported_message, state.state.message.resourceId())
    }

    @Test
    fun anOrdinaryFailureKeepsTheCallSiteCopy() {
        val mapper = ErrorMapperUseCase(sendEmail = mockk(relaxed = true), viewOnlyContent = mockk(relaxed = true))

        val state =
            mapper.mapToState(
                error = error(RuntimeException("boom")),
                title = stringRes(R.string.error_general_title),
            )

        assertEquals(R.string.error_general_title, state.state.title.resourceId())
        assertNotEquals(R.string.ledger_unsupported_message, state.state.message.resourceId())
    }

    @Test
    fun theErrorDialogShowsTheLedgerCopyInsteadOfAStackTrace() {
        val vm =
            ErrorVM(
                args = ErrorArgs.General(AccountOperationUnsupportedException.ledger()),
                navigationRouter = mockk<NavigationRouter>(relaxed = true),
                sendEmailUseCase = mockk(relaxed = true),
                viewOnlyContent = mockk(relaxed = true),
            )

        assertEquals(
            R.string.ledger_unsupported_title,
            vm.state("error", null).title
                .resourceId()
        )
        assertEquals(
            R.string.ledger_unsupported_message,
            vm.state("error", null).message
                .resourceId()
        )
    }

    @Test
    fun unknownErrorsUseFixedWalletGuidance() {
        val vm =
            ErrorVM(
                args = ErrorArgs.General(RuntimeException("boom")),
                navigationRouter = mockk<NavigationRouter>(relaxed = true),
                sendEmailUseCase = mockk(relaxed = true),
                viewOnlyContent = mockk(relaxed = true),
            )

        assertEquals(
            R.string.error_general_title,
            vm.state("error", null).title
                .resourceId()
        )
        assertEquals(
            R.string.error_general_message,
            vm.state("error", null).message
                .resourceId()
        )
    }

    private fun error(cause: Throwable) =
        LceContent.Error(cause = cause, restart = {}, dismiss = {})

    private fun StringResource.resourceId(): Int = (this as StringResource.ByResource).resource
}
