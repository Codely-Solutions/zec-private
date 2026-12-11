@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.contact

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import co.electriccoin.zcash.ui.screen.error.DialogView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun UpdateGenericABContactScreen(args: UpdateABContactTarget, sourceEntryId: String) {
    val viewModel = koinViewModel<UpdateGenericABContactVM> { parametersOf(args, sourceEntryId) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    BackHandler(state != null) { state?.onBack?.invoke() }
    val permits = rememberContactSaveOrigin(sourceEntryId)
    state?.let {
        ABContactView(
            state = it.copy(
                positiveButton = if (it.negativeButton == null) it.positiveButton else {
                    it.positiveButton.bindContactAction(permits) { viewModel.onUpdateButtonClick(permits) }
                },
                negativeButton = it.negativeButton?.bindContactAction(permits) {
                    viewModel.onDeleteButtonClick(permits)
                },
            ),
        )
    }
    val dialogState by viewModel.dialogState.collectAsStateWithLifecycle()
    dialogState?.let {
        DialogView(state = it)
    }
}

@Serializable
data class UpdateGenericABContactArgs(
    val address: String,
    val chain: String?,
) : UpdateABContactTarget

@Serializable
data class UpdateABContactByIdentityArgs(val identity: String) : UpdateABContactTarget

sealed interface UpdateABContactTarget
