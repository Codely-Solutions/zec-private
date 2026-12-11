@file:Suppress("ktlint:standard:filename")

package co.electriccoin.zcash.ui.screen.contact

import androidx.activity.compose.BackHandler
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.ZodlInfoBottomSheetView
import co.electriccoin.zcash.ui.screen.error.DialogView
import kotlinx.serialization.Serializable
import org.koin.androidx.compose.koinViewModel
import org.koin.core.parameter.parametersOf

@Composable
internal fun UpdateGenericABContactScreen(args: UpdateABContactTarget, entry: NavBackStackEntry) {
    val viewModel = koinViewModel<UpdateGenericABContactVM> { parametersOf(args) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val unavailable by viewModel.contactUnavailable.collectAsStateWithLifecycle()
    if (unavailable) {
        ContactUnavailable(viewModel::onBack)
    } else {
        val origin = rememberContactSaveOrigin(entry)
        BackHandler(state != null) { state?.onBack?.invoke() }
        state?.let {
            val editor = it.bindSave(origin) { viewModel.onUpdateButtonClick(origin) }
            ABContactView(
                state = editor.copy(
                    negativeButton = editor.negativeButton?.bindContactAction(origin) {
                        viewModel.onDeleteButtonClick(origin)
                    },
                ),
            )
        }
        val dialogState by viewModel.dialogState.collectAsStateWithLifecycle()
        dialogState?.takeIf { viewModel.canShowDeleteDialog() }?.let { DialogView(state = it) }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ContactUnavailable(onBack: () -> Unit) {
    ZodlInfoBottomSheetView(
        onBack = onBack,
        primaryButton = ButtonState(
            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_back),
            onClick = onBack,
        ),
    ) {
        Text(stringResource(R.string.contact_error_unavailable_title), style = ZashiTypography.header6)
        Text(stringResource(R.string.contact_error_unavailable_message), style = ZashiTypography.textSm)
    }
}

@Serializable
data class UpdateGenericABContactArgs(
    val address: String,
    val chain: String?
) : UpdateABContactTarget

@Serializable
data class UpdateABContactByIdentityArgs(val identity: String) : UpdateABContactTarget

sealed interface UpdateABContactTarget
