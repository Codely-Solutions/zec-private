package co.electriccoin.zcash.ui.screen.swap

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.NativeKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.validateSwapRecipient
import co.electriccoin.zcash.ui.common.repository.EnhancedABContact
import co.electriccoin.zcash.ui.design.component.ChipButtonState
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.TextFieldState
import co.electriccoin.zcash.ui.design.component.ZashiAddressTextField
import co.electriccoin.zcash.ui.design.component.ZashiChipButton
import co.electriccoin.zcash.ui.design.component.ZashiImageButton
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes

internal data class SavedSwapRecipient(
    val chip: ChipButtonState,
    val network: StringResource?,
    val address: String?
)

internal fun EnhancedABContact.savedRecipient(enabled: Boolean, onRemove: () -> Unit) =
    SavedSwapRecipient(
        chip = ChipButtonState(
            text = stringRes(contact.name),
            onClick = onRemove,
            endIcon = co.electriccoin.zcash.ui.design.R.drawable.ic_chip_close,
            isEnabled = enabled
        ),
        network = blockchain?.chainName,
        address = validateSwapRecipient(address, blockchain?.chainTicker).input?.address
    )

@Composable
internal fun SwapRecipientField(
    address: TextFieldState,
    placeholder: StringResource,
    saved: SavedSwapRecipient?,
    book: IconButtonState,
    scanner: IconButtonState,
    bookTag: String,
    scanTag: String,
    isRefund: Boolean = false,
) {
    ZashiAddressTextField(
        state = address,
        modifier =
            Modifier
                .fillMaxWidth()
                .onPreviewKeyEvent {
                    if (saved?.chip?.isEnabled == true && it.nativeKeyEvent.keyCode == NativeKeyEvent.KEYCODE_DEL) {
                        if (it.nativeKeyEvent.action == NativeKeyEvent.ACTION_DOWN) {
                            saved.chip.onClick()
                        }
                        true
                    } else {
                        false
                    }
                },
        placeholder =
            if (saved == null) {
                {
                    Text(
                        text = placeholder.getValue(),
                        style = ZashiTypography.textMd,
                        color = ZashiColors.Inputs.Default.text
                    )
                }
            } else {
                null
            },
        prefix =
            if (saved == null) {
                null
            } else {
                {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxHeight()
                                .padding(top = 3.5.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        ZashiChipButton(
                            saved.chip,
                            onClickLabel =
                                stringRes(
                                    if (isRefund) R.string.swap_clear_refund_address else R.string.swap_clear_recipient
                                ).getValue(),
                            contentPadding = PaddingValues(start = 10.dp, top = 4.5.dp, end = 4.5.dp, bottom = 4.5.dp),
                            useTint = false,
                            shape = RoundedCornerShape(6.dp),
                            color = ZashiColors.Tags.surfacePrimary,
                            border = BorderStroke(1.dp, ZashiColors.Tags.surfaceStroke),
                            textStyle =
                                ZashiTypography.textSm.copy(
                                    color = ZashiColors.Text.textPrimary,
                                    fontWeight = FontWeight.Medium
                                )
                        )
                    }
                }
            },
        suffix = {
            Row(
                verticalAlignment = Alignment.Top
            ) {
                ZashiImageButton(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .testTag(bookTag),
                    state = book
                )
                Spacer(4.dp)
                ZashiImageButton(
                    modifier =
                        Modifier
                            .size(36.dp)
                            .testTag(scanTag),
                    state = scanner
                )
            }
        },
        keyboardOptions =
            KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Done
            ),
    )
    if (saved?.address != null) {
        Text(
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            text = listOfNotNull(saved.network?.getValue(), saved.address).joinToString("\n"),
            style = ZashiTypography.textSm.copy(textDirection = TextDirection.Ltr),
            color = ZashiColors.Text.textSecondary
        )
    }
}
