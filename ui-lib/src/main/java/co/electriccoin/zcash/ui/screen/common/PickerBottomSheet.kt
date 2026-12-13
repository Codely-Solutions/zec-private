package co.electriccoin.zcash.ui.screen.common

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.runtime.Composable
import co.electriccoin.zcash.ui.design.component.ModalBottomSheetState
import co.electriccoin.zcash.ui.design.component.ZashiScreenModalBottomSheet

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T : ModalBottomSheetState> PickerBottomSheet(
    state: T?,
    content: @Composable ColumnScope.(T, PaddingValues) -> Unit,
) {
    ZashiScreenModalBottomSheet(
        state = state,
        // The full-screen picker owns dismissal through its toolbar and BackHandler.
        properties = ModalBottomSheetProperties(
            shouldDismissOnBackPress = false,
            shouldDismissOnClickOutside = false,
        ),
        sheetGesturesEnabled = false,
        dragHandle = null,
        content = content,
    )
}
