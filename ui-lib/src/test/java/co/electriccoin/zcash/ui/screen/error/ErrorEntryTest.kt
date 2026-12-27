package co.electriccoin.zcash.ui.screen.error

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.SynchronizerError
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class ErrorEntryTest {
    @Test
    fun missingOrSupersededRoutesDoNotConsumeAnotherError() {
        val navigation = NavigateToErrorUseCase(mockk<NavigationRouter>())
        val routes = mutableListOf<Any>()
        val first = ErrorArgs.General(IllegalStateException("private"))
        val second = ErrorArgs.General(IllegalArgumentException("replacement"))
        navigation(first) { routes.add(it) }
        navigation(second) { routes.add(it) }
        val current = assertIs<ErrorDialog>(routes.last())
        assertNotEquals(routes.first(), current)
        assertNull(navigation.take(routes.first()))
        assertNull(navigation.take(SyncErrorArgs(current.token)))
        assertNull(navigation.take(ErrorBottomSheet(current.token)))
        assertNull(NavigateToErrorUseCase(mockk()).take(current))
        assertSame(second, navigation.take(current.copy()))
        assertNull(navigation.take(current))
    }

    @Test
    fun genericSyncFailureRemainsABottomSheet() {
        val navigation = NavigateToErrorUseCase(mockk())
        val failure = ErrorArgs.SyncError(SynchronizerError.Setup(null))
        navigation(failure) { route ->
            assertSame(failure, navigation.take(assertIs<ErrorBottomSheet>(route)))
        }
    }
}
