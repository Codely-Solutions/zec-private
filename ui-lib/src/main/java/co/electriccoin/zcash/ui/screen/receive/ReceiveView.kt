package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.receive.ReceiveContent
import co.electriccoin.zcash.receive.ReceiveLabels
import co.electriccoin.zcash.receive.ReceivePanelColors
import co.electriccoin.zcash.receive.ReceiveReceiver
import co.electriccoin.zcash.receive.ReceiveStyle
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppbar
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.component.IconButtonState
import co.electriccoin.zcash.ui.design.component.ZashiImageButton
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.component.zashiFrostedHeader
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.Compose
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.scaffoldScrollPadding
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.design.R as DesignR

@Composable
internal fun ReceiveView(
    state: ReceiveState,
    appBarState: ZashiMainTopAppBarState?,
) {
    val shielded = state.items?.firstOrNull { it.isShielded }
    if (shielded == null) {
        CircularScreenProgressIndicator()
        return
    }
    ReceiveScaffold(state, shielded, state.items.firstOrNull { !it.isShielded }, appBarState)
}

@Composable
private fun ReceiveScaffold(
    state: ReceiveState,
    shielded: ReceiveAddressState,
    transparent: ReceiveAddressState?,
    appBarState: ZashiMainTopAppBarState?,
) {
    val hazeState = rememberZashiFrostState()
    BlankBgScaffold(
        topBar = {
            Box(Modifier.fillMaxWidth().zashiFrostedHeader(hazeState)) {
                ZashiTopAppbar(
                    title = stringRes(R.string.receive_title, CURRENCY_TICKER),
                    state = appBarState,
                    showHideBalances = false,
                    colors = ZcashTheme.colors.topAppBarColors.copyColors(containerColor = Color.Transparent),
                    onBack = state.onBack,
                )
            }
        },
    ) { paddingValues ->
        Box(Modifier.fillMaxSize().zashiFrostSource(hazeState)) {
            ReceiveContent(
                addresses = ReceiveAddresses(
                    shielded = shielded.subtitle.getValue().text,
                    transparent = transparent?.subtitle?.getValue()?.text,
                    selection = if (shielded.isExpanded) ReceiveReceiver.SHIELDED else ReceiveReceiver.TRANSPARENT,
                ),
                labels = ReceiveLabels(
                    shieldedTitle = shielded.title.getValue(),
                    transparentTitle = transparent?.title?.getValue().orEmpty(),
                    copy = stringResource(R.string.receive_copy),
                    request = stringResource(R.string.receive_request),
                    accountNotice = if (state.viewOnly) stringResource(R.string.receive_view_only_notice) else null,
                ),
                style = receiveStyle(shielded.colorMode == ReceiveAddressState.ColorMode.ZASHI),
                shieldedBadge = painterResource(DesignR.drawable.ic_zec_shielded),
                accountIcon = { shielded.icon.Compose(it) },
                helpButton = { receiver, modifier, onClick ->
                    val address = if (receiver == ReceiveReceiver.SHIELDED) shielded else checkNotNull(transparent)
                    ReceiveHelpButton(receiver, address.infoIconButton, onClick, modifier)
                },
                onAction = { row, action ->
                    val address = if (row.isShielded) shielded else checkNotNull(transparent)
                    address.handle(action)
                },
                modifier = Modifier.scaffoldScrollPadding(paddingValues, top = paddingValues.calculateTopPadding()),
            )
        }
    }
}

private fun ReceiveAddressState.handle(action: ReceiveAction) {
    when (action) {
        ReceiveAction.EXPAND -> onClick()
        ReceiveAction.HELP -> infoIconButton.onClick()
        ReceiveAction.COPY -> onCopyClicked()
        ReceiveAction.QR -> onQrClicked()
        ReceiveAction.REQUEST -> onRequestClicked()
    }
}

@Composable
private fun receiveStyle(isSoftwareAccount: Boolean): ReceiveStyle =
    ReceiveStyle(
        shieldedPanel =
            if (isSoftwareAccount) {
                ReceivePanelColors(
                    ZashiColors.Utility.Purple.utilityPurple50,
                    ZashiColors.Utility.Purple.utilityPurple100,
                    ZashiColors.Utility.Purple.utilityPurple800,
                )
            } else {
                ReceivePanelColors(
                    ZashiColors.Utility.Indigo.utilityIndigo50,
                    ZashiColors.Utility.Indigo.utilityIndigo100,
                    ZashiColors.Utility.Indigo.utilityIndigo800,
                )
            },
        transparentPanel = ReceivePanelColors(
            ZashiColors.Surfaces.bgSecondary,
            ZashiColors.Surfaces.bgTertiary,
            ZashiColors.Text.textPrimary,
        ),
        primaryText = ZashiColors.Text.textPrimary,
        secondaryText = ZashiColors.Text.textTertiary,
        title = ZashiTypography.textMd,
        body = ZashiTypography.textSm,
        smallSpacing = ZcashTheme.dimens.spacingSmall,
        regularSpacing = ZcashTheme.dimens.spacingDefault,
    )

@Composable
private fun ReceiveHelpButton(
    receiver: ReceiveReceiver,
    button: IconButtonState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val description = when (receiver) {
        ReceiveReceiver.SHIELDED -> DesignR.string.receive_help_shielded_title
        ReceiveReceiver.TRANSPARENT -> DesignR.string.receive_help_transparent_title
    }
    ZashiImageButton(
        state = button.copy(
            contentDescription = button.contentDescription ?: stringRes(description),
            onClick = onClick,
        ),
        modifier = modifier,
    )
}
