package co.electriccoin.zcash.ui.screen.viewingkey.alreadyimported

import androidx.compose.runtime.Immutable
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ButtonStyle
import co.electriccoin.zcash.ui.design.component.ModalBottomSheetState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.viewingkey.R

/**
 * Explain whether the account already existed or was added without saving its selection.
 */
@Immutable
internal data class AlreadyImportedVKState(
    val icon: ImageResource.ByDrawable,
    val title: StringResource,
    val message: StringResource,
    val closeButton: ButtonState,
    override val onBack: () -> Unit,
) : ModalBottomSheetState {
    companion object {
        val preview: AlreadyImportedVKState = create(onBack = {})

        fun create(selectionFailed: Boolean = false, onBack: () -> Unit) =
            AlreadyImportedVKState(
                icon = ImageResource.ByDrawable(R.drawable.view_only_ic_alert),
                title =
                    stringRes(
                        if (selectionFailed) R.string.view_only_selection_failed_title
                        else R.string.view_only_already_imported_title
                    ),
                message =
                    stringRes(
                        if (selectionFailed) R.string.view_only_selection_failed_message
                        else R.string.view_only_already_imported_message
                    ),
                closeButton =
                    ButtonState(
                        text =
                            stringRes(
                                if (selectionFailed) R.string.view_only_selection_failed_close
                                else R.string.view_only_already_imported_close
                            ),
                        style = ButtonStyle.PRIMARY,
                        onClick = onBack,
                    ),
                onBack = onBack,
            )
    }
}
