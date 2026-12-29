@file:Suppress("TooManyFunctions")

package co.electriccoin.zcash.ui.screen.request.view

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.runtime.Composable
import co.electriccoin.zcash.ui.screen.qrcode.AddressUnavailable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import cash.z.ecc.sdk.type.ZcashCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.CircularScreenProgressIndicator
import co.electriccoin.zcash.ui.design.component.ZashiBottomBar
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.component.ZashiTopAppBarCloseNavigation
import co.electriccoin.zcash.ui.design.component.ZashiSmallTopAppBar
import co.electriccoin.zcash.ui.design.component.ZashiTopAppBarBackNavigation
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.component.zashiFrostedFooter
import co.electriccoin.zcash.ui.design.component.zashiFrostedHeader
import co.electriccoin.zcash.ui.design.newcomponent.PreviewScreens
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.screen.request.model.AmountState
import co.electriccoin.zcash.ui.screen.request.model.MemoState
import co.electriccoin.zcash.ui.screen.request.model.QrCodeState
import co.electriccoin.zcash.ui.screen.request.model.Request
import co.electriccoin.zcash.ui.screen.request.model.RequestCurrency
import co.electriccoin.zcash.ui.screen.request.model.RequestState

@Composable
@PreviewScreens
private fun RequestLoadingPreview() =
    ZcashTheme(appearanceMode = AppearanceMode.DARK) {
        RequestView(
            state = RequestState.Loading,
            snackbarHostState = SnackbarHostState(),
        )
    }

@Composable
@PreviewScreens
private fun RequestPreview() =
    ZcashTheme {
        RequestView(
            state =
                RequestState.Amount(
                    request =
                        Request(
                            amountState = AmountState("2.25", RequestCurrency.ZEC, true),
                            memoState = MemoState.Valid("", 0, "2.25"),
                            qrCodeState =
                                QrCodeState(
                                    "zcash:t1duiEGg7b39nfQee3XaTY4f5McqfyJKhBi?amount=1&memo=VGhpcyBpcyBhIHNpbXBsZSBt",
                                    "0.25",
                                    memo = "Text memo",
                                ),
                        ),
                    exchangeRateState = ExchangeRateState.OptedOut,
                    zcashCurrency = ZcashCurrency.ZEC,
                    onAmount = {},
                    onSwitch = {},
                    onBack = {}
                ) {},
            snackbarHostState = SnackbarHostState(),
        )
    }

@Composable
internal fun RequestView(
    state: RequestState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit = {},
) {
    when (state) {
        RequestState.Unavailable -> AddressUnavailable(onBack)

        RequestState.Loading -> {
            CircularScreenProgressIndicator()
        }

        is RequestState.Prepared -> {
            val hazeState = rememberZashiFrostState()
            BlankBgScaffold(
                topBar = {
                    RequestTopAppBar(
                        onBack = state.onBack,
                        close = (state as? RequestState.QrCode)?.onClose,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .zashiFrostedHeader(hazeState)
                    )
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                bottomBar = {
                    RequestBottomBar(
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
                    RequestContents(
                        state = state,
                        contentPadding = paddingValues,
                    )
                }
            }
        }
    }
}

@Composable
private fun RequestTopAppBar(
    onBack: () -> Unit,
    close: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    ZashiSmallTopAppBar(
        title = stringResource(id = R.string.receive_request),
        modifier = modifier,
        colors =
            ZcashTheme.colors.topAppBarColors.copyColors(
                containerColor = Color.Transparent
            ),
        navigationAction = {
            ZashiTopAppBarBackNavigation(onBack = onBack)
        },
        regularActions = { if (close != null) ZashiTopAppBarCloseNavigation(close) },
    )
}

@Composable
private fun RequestBottomBar(
    state: RequestState.Prepared,
    modifier: Modifier = Modifier,
) {
    ZashiBottomBar(
        modifier = modifier,
        isElevated = false,
        color = Color.Transparent
    ) {
        when (state) {
            is RequestState.Amount -> {
                ZashiButton(
                    text = stringResource(id = R.string.general_next),
                    onClick = state.onDone,
                    enabled = state.canContinue,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                )
            }

            is RequestState.Memo -> {
                ZashiButton(
                    enabled = state.request.memoState.isValid(),
                    onClick = state.onDone,
                    text = stringResource(id = R.string.receive_request),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                )
            }

            is RequestState.QrCode -> {

                ZashiButton(
                    text = stringResource(id = R.string.requestZec_summary_shareQR),
                    icon = R.drawable.ic_share,
                    onClick = state.onQrCodeShare,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                )

                Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

                ZashiButton(
                    colors = ZashiButtonDefaults.secondaryColors(),
                    onClick = state.onSharePaymentLink,
                    text = stringResource(
                        if (state.request.qrCodeState.memo.isNotBlank()) R.string.request_share_link_memo
                        else R.string.request_share_link
                    ),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp)
                )
            }
        }
    }
}

@Composable
private fun RequestContents(
    state: RequestState.Prepared,
    contentPadding: PaddingValues,
) {
    val scrollPadding =
        Modifier.padding(
            top = contentPadding.calculateTopPadding(),
            bottom = contentPadding.calculateBottomPadding()
        )

    when (state) {
        is RequestState.Amount -> {
            RequestAmountView(state = state, modifier = scrollPadding)
        }

        is RequestState.Memo -> {
            RequestMemoView(state = state, modifier = scrollPadding)
        }

        is RequestState.QrCode -> {
            RequestQrCodeView(state = state, modifier = scrollPadding)
        }
    }
}

@Composable
internal fun AutoSizingText(
    text: AnnotatedString,
    style: TextStyle,
    modifier: Modifier = Modifier
) {
    BasicText(
        text = text,
        style = style,
        modifier = modifier,
        maxLines = 1,
        autoSize = TextAutoSize.StepBased(
            minFontSize = with(LocalDensity.current) { 12.dp.toSp() },
            maxFontSize = style.fontSize,
        ),
    )
}
