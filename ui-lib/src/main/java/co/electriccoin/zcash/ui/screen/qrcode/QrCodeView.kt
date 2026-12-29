@file:Suppress("TooManyFunctions")

package co.electriccoin.zcash.ui.screen.qrcode

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment.Companion.CenterHorizontally
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import cash.z.ecc.android.sdk.fixture.WalletAddressFixture
import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.zcash.receive.AddressQrText
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.design.R as DesignR
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.component.ZashiBadge
import co.electriccoin.zcash.ui.design.component.ZashiBadgeColors
import co.electriccoin.zcash.ui.design.component.ZashiBottomBar
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.component.ZashiQr
import co.electriccoin.zcash.ui.design.component.ZashiSmallTopAppBar
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.component.zashiFrostedFooter
import co.electriccoin.zcash.ui.design.component.zashiFrostedHeader
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.stringRes
import kotlinx.coroutines.runBlocking

@Composable
@PreviewScreens
private fun QrCodeLoadingPreview() =
    ZcashTheme(appearanceMode = AppearanceMode.DARK) {
        QrCodeView(
            state = QrCodeState.Loading,
            snackbarHostState = SnackbarHostState(),
            onBack = {},
        )
    }

@Composable
@PreviewScreens
private fun ZashiPreview() =
    ZcashTheme {
        val address = runBlocking { WalletAddressFixture.unified() }
        QrCodeView(
            state =
                QrCodeState.Prepared(
                    title = stringRes(R.string.accounts_zashi_shieldedAddress),
                    walletAddress = address,
                    onAddressCopy = {},
                    onQrCodeShare = {},
                ),
            snackbarHostState = SnackbarHostState(),
            onBack = {},
        )
    }

@Composable
@PreviewScreens
private fun KeystonePreview() =
    ZcashTheme {
        val address = runBlocking { WalletAddressFixture.unified() }
        QrCodeView(
            state =
                QrCodeState.Prepared(
                    title = stringRes(R.string.qr_code_wallet_address_shielded_keystone),
                    walletAddress = address,
                    onAddressCopy = {},
                    onQrCodeShare = {},
                ),
            snackbarHostState = SnackbarHostState(),
            onBack = {},
        )
    }

@Composable
internal fun QrCodeView(
    state: QrCodeState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
) {
    when (state) {
        QrCodeState.Unavailable -> AddressUnavailable(onBack)

        QrCodeState.Loading -> {
            CircularScreenProgressIndicator()
        }

        is QrCodeState.Prepared -> {
            val hazeState = rememberZashiFrostState()
            BlankBgScaffold(
                topBar = {
                    QrCodeTopAppBar(
                        onBack = onBack,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .zashiFrostedHeader(hazeState)
                    )
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    QrCodeBottomBar(
                        state = state,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .zashiFrostedFooter(hazeState)
                    )
                }
            ) { paddingValues ->
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .zashiFrostSource(hazeState)
                ) {
                    QrCodeContents(
                        state = state,
                        modifier =
                            Modifier.padding(
                                top = paddingValues.calculateTopPadding(),
                                bottom = paddingValues.calculateBottomPadding()
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun QrCodeTopAppBar(
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ZashiSmallTopAppBar(
        title = null,
        modifier = modifier,
        colors =
            ZcashTheme.colors.topAppBarColors.copyColors(
                containerColor = Color.Transparent
            ),
        navigationAction = {
            IconButton(
                onClick = onBack,
                modifier =
                    Modifier
                        .padding(horizontal = ZcashTheme.dimens.spacingDefault)
                        // Making the size bigger by 3.dp so the rounded image corners are not stripped out
                        .size(43.dp),
            ) {
                Image(
                    painter =
                        painterResource(
                            id = co.electriccoin.zcash.ui.design.R.drawable.ic_close_full
                        ),
                    contentDescription = stringResource(id = R.string.general_close),
                    modifier =
                        Modifier
                            .padding(all = 3.dp)
                )
            }
        },
    )
}

@Composable
private fun QrCodeBottomBar(
    state: QrCodeState.Prepared,
    modifier: Modifier = Modifier,
) {
    val buttonModifier =
        Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()

    ZashiBottomBar(
        modifier = modifier,
        isElevated = false,
        color = Color.Transparent
    ) {
        ZashiButton(
            text = stringResource(id = R.string.addressDetails_shareQR),
            icon = R.drawable.ic_share,
            onClick = { state.onQrCodeShare(state.walletAddress.address) },
            modifier = buttonModifier
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

        ZashiButton(
            text = stringResource(id = R.string.addressDetails_copyAddress),
            icon = R.drawable.ic_qr_copy,
            onClick = { state.onAddressCopy(state.walletAddress.address) },
            colors = ZashiButtonDefaults.secondaryColors(),
            modifier = buttonModifier
        )
    }
}

@Composable
private fun QrCodeContents(
    state: QrCodeState.Prepared,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .then(modifier)
                .padding(horizontal = ZcashTheme.dimens.screenHorizontalSpacingRegular),
    ) {
        Spacer(Modifier.height(ZcashTheme.dimens.spacingDefault))

        state.receiverNotice?.let { ViewOnlyReceiverNotice(it.getValue()) }
        QrCodePanel(state)
    }
}

@Composable
internal fun ViewOnlyReceiverNotice(text: String) {
    Text(
        text = text,
        color = ZashiColors.Text.textPrimary,
        style = ZashiTypography.textSm,
        textAlign = TextAlign.Center,
        modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
    )
}

@Composable
private fun QrCodePanel(
    state: QrCodeState.Prepared,
    modifier: Modifier = Modifier
) {
    Column(
        modifier =
            modifier
                .padding(vertical = ZcashTheme.dimens.spacingDefault),
        horizontalAlignment = CenterHorizontally
    ) {
        QrCode(
            state = state,
            modifier =
                Modifier
                    .padding(horizontal = 24.dp),
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingUpLarge))

        val addressType = state.walletAddress.toAddressType()

        ZashiBadge(
            text = stringResource(id = addressType.badgeText),
            leadingIconVector = painterResource(id = addressType.badgeIcon),
            colors = addressType.badgeColors()
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))

        Text(
            text = state.title.getValue(),
            color = ZashiColors.Text.textPrimary,
            style = ZashiTypography.textXl,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingDefault))

        AddressQrText(
            address = state.walletAddress.address,
            abbreviate = addressType != AddressType.TRANSPARENT,
            style = ZashiTypography.textSm.copy(color = ZashiColors.Text.textTertiary),
            onCopy = state.onAddressCopy,
            showLabel = stringResource(R.string.qr_address_show),
            hideLabel = stringResource(R.string.qr_address_shorten),
            copyLabel = stringResource(R.string.addressDetails_copyAddress),
        )
    }
}

@Composable
private fun ColumnScope.QrCode(
    state: QrCodeState.Prepared,
    modifier: Modifier = Modifier
) {
    val addressType = state.walletAddress.toAddressType()
    ZashiQr(
        state =
            state.toQrState(
                contentDescription = stringRes(addressType.qrContentDescription),
                centerImageResId = addressType.qrCenterImage
            ),
        modifier = modifier.align(CenterHorizontally),
    )
}

private enum class AddressType {
    UNIFIED,
    SAPLING,
    TRANSPARENT;

    val badgeText: Int
        get() =
            when (this) {
                UNIFIED, SAPLING -> R.string.component_maxPrivacy
                TRANSPARENT -> R.string.component_lowPrivacy
            }

    val badgeIcon: Int
        get() =
            when (this) {
                UNIFIED, SAPLING -> R.drawable.ic_solid_check
                TRANSPARENT -> R.drawable.ic_alert_circle
            }

    @Composable
    fun badgeColors() =
        when (this) {
            UNIFIED, SAPLING -> {
                ZashiBadgeColors(
                    border = ZashiColors.Utility.Purple.utilityPurple200,
                    text = ZashiColors.Utility.Purple.utilityPurple700,
                    container = ZashiColors.Utility.Purple.utilityPurple50,
                )
            }

            TRANSPARENT -> {
                ZashiBadgeColors(
                    border = ZashiColors.Utility.WarningYellow.utilityOrange200,
                    text = ZashiColors.Utility.WarningYellow.utilityOrange700,
                    container = ZashiColors.Utility.WarningYellow.utilityOrange50,
                )
            }
        }

    val qrContentDescription: Int
        get() =
            when (this) {
                UNIFIED -> R.string.qr_code_unified_content_description
                SAPLING -> R.string.qr_code_sapling_content_description
                TRANSPARENT -> R.string.qr_code_transparent_content_description
            }

    val qrCenterImage: Int
        get() =
            when (this) {
                UNIFIED, SAPLING -> R.drawable.ic_zec_qr_shielded
                TRANSPARENT -> R.drawable.ic_zec_qr_transparent
            }
}

private fun WalletAddress.toAddressType() =
    when (this) {
        is WalletAddress.Unified -> AddressType.UNIFIED
        is WalletAddress.Sapling -> AddressType.SAPLING
        is WalletAddress.Transparent -> AddressType.TRANSPARENT
        else -> error("Unsupported address type: $this")
    }

@Composable
internal fun AddressUnavailable(onBack: () -> Unit) {
    BlankBgScaffold { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(24.dp),
            horizontalAlignment = CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = stringResource(DesignR.string.receive_unavailable_title),
                style = ZashiTypography.textXl,
                color = ZashiColors.Text.textPrimary,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = stringResource(DesignR.string.receive_unavailable_message),
                style = ZashiTypography.textSm,
                color = ZashiColors.Text.textTertiary,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(24.dp))
            ZashiButton(
                text = stringResource(DesignR.string.general_back),
                onClick = onBack,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
