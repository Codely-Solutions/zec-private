package co.electriccoin.zcash.ui.screen.receive

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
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
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.Compose
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.scaffoldScrollPadding
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.fixture.ZashiMainTopAppBarStateFixture
import co.electriccoin.zcash.ui.util.CURRENCY_TICKER
import co.electriccoin.zcash.ui.design.R as DesignR

@Composable
internal fun ReceiveView(
    state: ReceiveState,
    appBarState: ZashiMainTopAppBarState?,
) {
    when (state) {
        is ReceiveState.Loading -> CircularScreenProgressIndicator()
        is ReceiveState.Ready -> ReceiveScaffold(state, appBarState)
    }
}

@Composable
private fun ReceiveScaffold(state: ReceiveState.Ready, appBarState: ZashiMainTopAppBarState?) {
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
                addresses = state.addresses,
                labels = ReceiveLabels(
                    shieldedTitle = state.shieldedTitle.getValue(),
                    transparentTitle = state.transparentTitle.getValue(),
                    copy = stringResource(R.string.receive_copy),
                    request = stringResource(R.string.receive_request),
                ),
                style = receiveStyle(state.isSoftwareAccount),
                shieldedBadge = painterResource(DesignR.drawable.ic_zec_shielded),
                accountIcon = { state.icon.Compose(it) },
                helpButton = { receiver, modifier, onClick ->
                    ReceiveHelpButton(receiver, state.isSoftwareAccount, onClick, modifier)
                },
                onAction = state.onAction,
                modifier = Modifier.scaffoldScrollPadding(paddingValues, top = paddingValues.calculateTopPadding()),
            )
        }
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
    isSoftwareAccount: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shielded = receiver == ReceiveReceiver.SHIELDED
    val icon = when {
        !shielded -> R.drawable.ic_receive_zcash_info
        isSoftwareAccount -> R.drawable.ic_receive_zashi_shielded_info
        else -> R.drawable.ic_receive_ks_shielded_info
    }
    val description =
        if (shielded) DesignR.string.receive_help_shielded_title else DesignR.string.receive_help_transparent_title
    ZashiImageButton(
        state = IconButtonState(icon, contentDescription = stringRes(description), onClick = onClick),
        modifier = modifier,
    )
}

@PreviewScreens
@Composable
private fun LoadingPreview() =
    ZcashTheme(appearanceMode = AppearanceMode.DARK) {
        ReceiveView(ReceiveState.Loading(onBack = {}), ZashiMainTopAppBarStateFixture.new())
    }

@PreviewScreens
@Composable
private fun ZashiPreview() = ReceivePreview(isSoftwareAccount = true)

@PreviewScreens
@Composable
private fun KeystonePreview() = ReceivePreview(isSoftwareAccount = false)

@Composable
private fun ReceivePreview(isSoftwareAccount: Boolean) =
    ZcashTheme {
        ReceiveView(
            state = ReceiveState.Ready(
                addresses = ReceiveAddresses("synthetic-shielded-receiver", "synthetic-transparent-receiver"),
                icon = imageRes(
                    if (isSoftwareAccount) R.drawable.ic_zec_round_full else DesignR.drawable.ic_item_keystone
                ),
                shieldedTitle = stringRes(R.string.accounts_zashi_shieldedAddress),
                transparentTitle = stringRes(R.string.accounts_zashi_transparentAddress),
                isSoftwareAccount = isSoftwareAccount,
                onAction = { _, _ -> },
                onBack = {},
            ),
            appBarState = ZashiMainTopAppBarStateFixture.new(),
        )
    }
