package co.electriccoin.zcash.receive

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.receive.resources.Res
import co.electriccoin.zcash.receive.resources.ic_copy_shielded
import co.electriccoin.zcash.receive.resources.ic_qr_code_shielded
import co.electriccoin.zcash.receive.resources.ic_receive_info
import co.electriccoin.zcash.receive.resources.ic_request_shielded
import co.electriccoin.zcash.receive.resources.receive_qr
import co.electriccoin.zcash.receive.resources.receive_warning
import co.electriccoin.zcash.receive.resources.receive_public_notice
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource
import org.jetbrains.compose.resources.stringResource

data class ReceivePanelColors(val container: Color, val button: Color, val buttonText: Color)

data class ReceiveStyle(
    val shieldedPanel: ReceivePanelColors,
    val transparentPanel: ReceivePanelColors,
    val primaryText: Color,
    val secondaryText: Color,
    val title: TextStyle,
    val body: TextStyle,
    val smallSpacing: Dp,
    val regularSpacing: Dp,
)

data class ReceiveLabels(
    val shieldedTitle: String,
    val transparentTitle: String,
    val copy: String,
    val request: String,
    val accountNotice: String? = null,
)

@Suppress("LongParameterList")
@Composable
fun ReceiveContent(
    addresses: ReceiveAddresses,
    labels: ReceiveLabels,
    style: ReceiveStyle,
    shieldedBadge: Painter,
    accountIcon: @Composable (Modifier) -> Unit,
    helpButton: @Composable (ReceiveReceiver, Modifier, () -> Unit) -> Unit,
    onAction: (ReceiveAddressRow, ReceiveAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .then(modifier)
                .padding(style.smallSpacing),
    ) {
        labels.accountNotice?.let { notice ->
            BasicText(
                text = notice,
                style = style.body.copy(color = style.primaryText),
                modifier = Modifier.padding(horizontal = 8.dp).fillMaxWidth(),
            )
            Spacer(Modifier.height(12.dp))
        }
        addresses.rows().forEachIndexed { index, row ->
            if (index != 0) Spacer(Modifier.height(8.dp))
            AddressPanel(
                row = row,
                labels = labels,
                style = style,
                shieldedBadge = shieldedBadge,
                accountIcon = accountIcon,
                helpButton = helpButton,
                onAction = { onAction(row, it) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
        Spacer(Modifier.height(24.dp))
        Spacer(Modifier.weight(1f))
        Image(
            modifier = Modifier.align(Alignment.CenterHorizontally),
            painter = painterResource(Res.drawable.ic_receive_info),
            contentDescription = null,
        )
        Spacer(Modifier.height(8.dp))
        BasicText(
            text = stringResource(Res.string.receive_warning),
            style = style.body.copy(color = style.secondaryText, textAlign = TextAlign.Center),
            modifier = Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
        )
        Spacer(Modifier.height(8.dp))
    }
}

@Suppress("LongParameterList")
@Composable
private fun AddressPanel(
    row: ReceiveAddressRow,
    labels: ReceiveLabels,
    style: ReceiveStyle,
    shieldedBadge: Painter,
    accountIcon: @Composable (Modifier) -> Unit,
    helpButton: @Composable (ReceiveReceiver, Modifier, () -> Unit) -> Unit,
    onAction: (ReceiveAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = if (row.isShielded) style.shieldedPanel else style.transparentPanel
    val shape = RoundedCornerShape(20.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier =
            modifier
                .wrapContentHeight()
                .background(colors.container, shape)
                .clip(shape)
                .clickable { onAction(ReceiveAction.EXPAND) }
                .padding(16.dp),
    ) {
        AddressHeading(row, labels, style, shieldedBadge, accountIcon, helpButton, onAction)
        AnimatedVisibility(visible = row.isExpanded) {
            Column {
                if (!row.isShielded) {
                    BasicText(
                        text = stringResource(Res.string.receive_public_notice),
                        style = style.body.copy(color = style.primaryText),
                        modifier = Modifier.padding(top = style.regularSpacing),
                    )
                }
                AddressActions(row, labels, style, colors, onAction, Modifier.padding(top = style.regularSpacing))
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun AddressHeading(
    row: ReceiveAddressRow,
    labels: ReceiveLabels,
    style: ReceiveStyle,
    shieldedBadge: Painter,
    accountIcon: @Composable (Modifier) -> Unit,
    helpButton: @Composable (ReceiveReceiver, Modifier, () -> Unit) -> Unit,
    onAction: (ReceiveAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth()) {
        Box {
            accountIcon(Modifier.size(40.dp))
            if (row.isShielded) {
                Image(
                    painter = shieldedBadge,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp).align(Alignment.BottomEnd).offset(1.5.dp, 0.5.dp),
                )
            }
        }
        Spacer(Modifier.width(style.regularSpacing))
        Column(Modifier.weight(1f)) {
            BasicText(
                text = if (row.isShielded) labels.shieldedTitle else labels.transparentTitle,
                style = style.title.copy(color = style.primaryText, fontWeight = FontWeight.SemiBold),
            )
            Spacer(Modifier.height(4.dp))
            BasicText(
                text = compactAddress(row.address),
                style = style.body.copy(color = style.secondaryText, fontFamily = FontFamily.Monospace),
            )
        }
        Spacer(Modifier.width(style.smallSpacing))
        helpButton(row.receiver, Modifier.size(32.dp)) { onAction(ReceiveAction.HELP) }
    }
}

@Composable
private fun AddressActions(
    row: ReceiveAddressRow,
    labels: ReceiveLabels,
    style: ReceiveStyle,
    colors: ReceivePanelColors,
    onAction: (ReceiveAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val qrLabel = stringResource(Res.string.receive_qr)
    val actions =
        buildList {
            if (row.isShielded) add(AddressButton(ReceiveAction.COPY, labels.copy, Res.drawable.ic_copy_shielded))
            add(AddressButton(ReceiveAction.QR, qrLabel, Res.drawable.ic_qr_code_shielded))
            add(AddressButton(ReceiveAction.REQUEST, labels.request, Res.drawable.ic_request_shielded))
        }
    val textStyle =
        style.body.copy(color = colors.buttonText, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    val textMeasurer = rememberTextMeasurer()
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val longestLabel = actions.maxOf { textMeasurer.measure(it.label, textStyle, softWrap = false).size.width }
        val minButtonWidth = with(LocalDensity.current) { longestLabel.toDp() } + 24.dp
        val buttonsPerRow =
            ((maxWidth + style.smallSpacing) / (minButtonWidth + style.smallSpacing)).toInt().coerceIn(1, actions.size)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(style.smallSpacing),
            verticalArrangement = Arrangement.spacedBy(style.smallSpacing),
            maxItemsInEachRow = buttonsPerRow,
            modifier = Modifier.fillMaxWidth(),
        ) {
            actions.forEach { button ->
                ReceiveActionButton(
                    colors = colors,
                    textStyle = textStyle,
                    icon = painterResource(button.icon),
                    text = button.label,
                    onClick = { onAction(button.action) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

private data class AddressButton(val action: ReceiveAction, val label: String, val icon: DrawableResource)

@Composable
private fun ReceiveActionButton(
    colors: ReceivePanelColors,
    textStyle: TextStyle,
    icon: Painter,
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(12.dp)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier.background(colors.button, shape).clip(shape).clickable(onClick = onClick).padding(12.dp),
    ) {
        Image(painter = icon, contentDescription = text, colorFilter = ColorFilter.tint(colors.buttonText))
        Spacer(Modifier.height(4.dp))
        BasicText(text = text, style = textStyle)
    }
}
