package co.electriccoin.zcash.ui.screen.error

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import org.koin.core.parameter.parametersOf

@Composable
fun AndroidErrorDialog(route: ErrorDialog, sourceEntryId: String) {
    val useCase = koinInject<NavigateToErrorUseCase>()
    val args = useCase.argsFor(route)
    if (args == null) {
        UnavailableErrorView(sourceEntryId)
        return
    }
    val vm = koinViewModel<ErrorVM> { parametersOf(args, route, sourceEntryId) }
    val state by vm.state.collectAsStateWithLifecycle()
    val access = koinInject<AppAccessSession>()
    val grant by access.grant.collectAsStateWithLifecycle()
    val openReset = vm.bindSeedReset(sourceEntryId, access, grant)
    DialogView(
        state = vm.bindBlankSupport(state, sourceEntryId, access, grant),
        bodyAction = if (openReset == null) null else {
            { WalletResetReviewLink(openReset) }
        },
    )
}

@Serializable
data class ErrorDialog(val id: String) : ErrorRoute
