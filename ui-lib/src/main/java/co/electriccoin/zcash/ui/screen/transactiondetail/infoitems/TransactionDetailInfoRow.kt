package co.electriccoin.zcash.ui.screen.transactiondetail.infoitems

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.repository.RecipientKind
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.component.ShimmerRectangle
import co.electriccoin.zcash.ui.design.component.heightDp
import co.electriccoin.zcash.ui.design.component.measureTextStyle
import co.electriccoin.zcash.ui.design.component.rememberZashiShimmer
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.Ellipsize
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.StyledStringResource
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.orHiddenString
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.design.util.stringResByAddress
import co.electriccoin.zcash.ui.design.util.withStyle
import com.valentinilk.shimmer.shimmer

@Composable
internal fun SentRecipientRow(
    contact: StringResource?,
    address: String?,
    expanded: Boolean,
    onCopy: (() -> Unit)?,
    kind: RecipientKind,
) {
    val recipient = address?.takeIf { it.isNotBlank() }
    val title = when (kind) {
        RecipientKind.PAYMENT -> R.string.transactionHistory_sentTo
        RecipientKind.MULTIPLE -> R.string.transaction_one_of_many
        RecipientKind.WALLET_ADDRESS -> R.string.transaction_wallet_address
    }
    val visible = LocalBalancesAvailable.current
    val showFullAddress = expanded && recipient != null && visible
    val name = contact?.takeUnless { showFullAddress }
    val label = name?.withStyle() ?: recipient?.let {
        stringResByAddress(it, if (showFullAddress) Ellipsize.NONE else Ellipsize.MIDDLE)
    } ?: return

    CompositionLocalProvider(LocalBalancesAvailable provides (name != null || LocalBalancesAvailable.current)) {
        val copy = onCopy?.takeIf { recipient != null && visible }
        TransactionDetailInfoRow(
            state = TransactionDetailInfoRowState(
                title = stringRes(title),
                message = label,
                trailingIcon = copy?.let { R.drawable.ic_transaction_detail_info_copy },
                onClick = copy,
            ),
            modifier = Modifier.fillMaxWidth(),
            stacked = showFullAddress || kind != RecipientKind.PAYMENT,
        )
    }
}

@Composable
internal fun TransactionTimingRow(value: StringResource, isPending: Boolean) {
    CompositionLocalProvider(LocalBalancesAvailable provides (isPending || LocalBalancesAvailable.current)) {
        TransactionDetailInfoRow(
            modifier = Modifier.fillMaxWidth(),
            stacked = !isPending,
            selectableValue = true,
            wrapMessage = true,
            state = TransactionDetailInfoRowState(
                title = stringRes(if (isPending) R.string.swapAndPay_status else R.string.transactionHistory_timestamp),
                message = value.withStyle(),
            )
        )
    }
}

@Composable
internal fun TransactionIdRow(
    id: StringResource,
    onCopy: () -> Unit,
    title: StringResource = stringRes(R.string.transactionList_transactionId),
) {
    TransactionDetailInfoRow(
        modifier = Modifier.fillMaxWidth(),
        stacked = true,
        state = TransactionDetailInfoRowState(
            title = title,
            message = id.withStyle(),
            trailingIcon = R.drawable.ic_transaction_detail_info_copy,
            onClick = onCopy,
        ),
    )
}

@Composable
fun TransactionDetailInfoRow(
    state: TransactionDetailInfoRowState,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 14.dp),
    wrapMessage: Boolean = false,
    stacked: Boolean = false,
    selectableValue: Boolean = false,
) {
    val visible = LocalBalancesAvailable.current
    TransactionDetailRowSurface(
        onClick = state.onClick?.takeIf { visible && state.message != null },
        modifier = modifier,
        contentPadding = contentPadding
    ) {
        if (stacked && state.message != null) {
            Column(Modifier.weight(1f)) {
                Text(state.title.getValue(), style = ZashiTypography.textSm, color = ZashiColors.Text.textTertiary)
                val value: @Composable () -> Unit = {
                    Text(
                        text = state.message orHiddenString
                            stringRes(co.electriccoin.zcash.ui.design.R.string.general_hideBalancesMost),
                        style = ZashiTypography.textSm,
                        color = ZashiColors.Text.textPrimary,
                    )
                }
                if (selectableValue) SelectionContainer(content = value) else value()
            }
        } else {
            Text(
                maxLines = 1,
                text = state.title.getValue(),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textTertiary
            )
            if (state.message != null) {
                Spacer(Modifier.width(16.dp))
                SelectionContainer(
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        maxLines = if (wrapMessage) Int.MAX_VALUE else 1,
                        text =
                            state.message orHiddenString
                                stringRes(co.electriccoin.zcash.ui.design.R.string.general_hideBalancesMost),
                        style = ZashiTypography.textSm,
                        color = ZashiColors.Text.textPrimary,
                        fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.End
                    )
                }
            } else {
                Spacer(Modifier.width(16.dp))
                Box(
                    modifier =
                        Modifier
                            .weight(1f)
                            .shimmer(rememberZashiShimmer()),
                    contentAlignment = Alignment.CenterEnd
                ) {
                    val textSize =
                        measureTextStyle(
                            style = ZashiTypography.textSm.copy(fontWeight = FontWeight.Medium)
                        )

                    ShimmerRectangle(
                        width = 64.dp,
                        height = textSize.size.heightDp,
                        color = ZashiColors.Surfaces.bgTertiary
                    )
                }
            }
        }
        if (visible && state.trailingIcon != null && state.message != null) {
            Spacer(Modifier.width(6.dp))
            Image(
                painter = painterResource(state.trailingIcon),
                contentDescription = null
            )
        } else if (visible && state.trailingIcon != null) {
            val painter = painterResource(state.trailingIcon)
            val height = with(LocalDensity.current) { painter.intrinsicSize.height.toDp() }
            Spacer(modifier = Modifier.height(height))
        }
    }
}

@Composable
fun TransactionDetailRowSurface(
    onClick: (() -> Unit)?,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val clickModifier =
        if (onClick != null) {
            Modifier.clickable(
                indication = null,
                interactionSource = remember { MutableInteractionSource() },
                onClick = onClick,
                role = Role.Button,
            )
        } else {
            Modifier
        }

    Row(
        modifier = modifier then clickModifier then Modifier.padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically
    ) {
        content()
    }
}

data class TransactionDetailInfoRowState(
    val title: StringResource,
    val message: StyledStringResource? = null,
    @field:DrawableRes val trailingIcon: Int? = null,
    val onClick: (() -> Unit)? = null,
)

@PreviewScreens
@Composable
private fun Preview() =
    ZcashTheme {
        BlankSurface {
            TransactionDetailInfoRow(
                state =
                    TransactionDetailInfoRowState(
                        title = stringRes("Title"),
                        message = stringRes("Message").withStyle(),
                        trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                        onClick = {}
                    )
            )
        }
    }

@PreviewScreens
@Composable
private fun LoadingPreview() =
    ZcashTheme {
        BlankSurface {
            TransactionDetailInfoRow(
                state =
                    TransactionDetailInfoRowState(
                        title = stringRes("Title"),
                        message = null,
                        trailingIcon = R.drawable.ic_transaction_detail_info_copy,
                        onClick = {}
                    )
            )
        }
    }
