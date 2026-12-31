@file:Suppress("TooManyFunctions")

package co.electriccoin.zcash.ui.screen.send.view

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import cash.z.ecc.android.sdk.model.Memo
import cash.z.ecc.android.sdk.model.WalletAddress
import cash.z.ecc.android.sdk.model.Zatoshi
import cash.z.ecc.android.sdk.model.ZecSend
import cash.z.ecc.android.sdk.type.AddressType
import cash.z.ecc.sdk.type.ZcashCurrency
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.common.appbar.ZashiTopAppbar
import co.electriccoin.zcash.ui.common.model.pqRecipientError
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.common.wallet.usableConversion
import co.electriccoin.zcash.ui.design.component.AppAlertDialog
import co.electriccoin.zcash.ui.design.component.BlankBgScaffold
import co.electriccoin.zcash.ui.design.component.BlankSurface
import co.electriccoin.zcash.ui.design.component.Spacer
import co.electriccoin.zcash.ui.design.component.ZashiAutoSizeText
import co.electriccoin.zcash.ui.design.component.ZashiButton
import co.electriccoin.zcash.ui.design.component.ZashiButtonDefaults
import co.electriccoin.zcash.ui.design.component.ZashiTextButton
import co.electriccoin.zcash.ui.design.component.ZashiTextField
import co.electriccoin.zcash.ui.design.component.ZashiTextFieldDefaults
import co.electriccoin.zcash.ui.design.component.rememberZashiFrostState
import co.electriccoin.zcash.ui.design.component.zashiFrostSource
import co.electriccoin.zcash.ui.design.component.zashiFrostedHeader
import co.electriccoin.zcash.ui.design.theme.ZcashTheme
import co.electriccoin.zcash.ui.design.theme.colors.ZashiColors
import co.electriccoin.zcash.ui.design.theme.typography.RobotoMonoFontFamily
import co.electriccoin.zcash.ui.design.theme.typography.ZashiTypography
import co.electriccoin.zcash.ui.design.util.getString
import co.electriccoin.zcash.ui.design.util.getValue
import co.electriccoin.zcash.ui.design.util.pressMorph
import co.electriccoin.zcash.ui.design.util.scaffoldPadding
import co.electriccoin.zcash.ui.design.util.stringResByFiatDisplayName
import co.electriccoin.zcash.ui.screen.balances.BalanceWidget
import co.electriccoin.zcash.ui.screen.balances.BalanceWidgetState
import co.electriccoin.zcash.ui.screen.send.SendTag
import co.electriccoin.zcash.ui.screen.send.model.AmountState
import co.electriccoin.zcash.ui.screen.send.model.roundedFiatEstimate
import co.electriccoin.zcash.ui.screen.send.model.MemoState
import co.electriccoin.zcash.ui.screen.send.model.hasDraft
import co.electriccoin.zcash.ui.screen.send.model.needsReplacement
import co.electriccoin.zcash.ui.screen.send.model.RecipientAddressState
import co.electriccoin.zcash.ui.screen.send.model.hasInvalidFiatInput
import co.electriccoin.zcash.ui.screen.send.model.isPublicRecipient
import co.electriccoin.zcash.ui.screen.send.model.changedMemoRecipient
import co.electriccoin.zcash.ui.screen.send.model.reviewMemo
import co.electriccoin.zcash.ui.screen.send.model.SendAddressBookState
import co.electriccoin.zcash.ui.screen.send.model.SendStage
import kotlinx.coroutines.launch

// TODO [#1260]: Cover Send screens UI with tests
// TODO [#1260]: https://github.com/Electric-Coin-Company/zashi-android/issues/1260
@Suppress("LongParameterList")
@Composable
fun Send(
    balanceWidgetState: BalanceWidgetState,
    sendStage: SendStage,
    onCreateZecSend: (ZecSend) -> Unit,
    onBack: () -> Unit,
    onQrScannerOpen: () -> Unit,
    hasCameraFeature: Boolean,
    recipientAddressState: RecipientAddressState,
    onRecipientAddressChange: (String) -> Unit,
    setAmountState: (AmountState) -> Unit,
    amountState: AmountState,
    setMemoState: (MemoState) -> Unit,
    memoState: MemoState,
    selectedAccount: WalletAccount?,
    exchangeRateState: ExchangeRateState,
    sendAddressBookState: SendAddressBookState,
    zashiMainTopAppBarState: ZashiMainTopAppBarState?,
    onReviewLink: (() -> Unit)? = null,
    onReviewMax: (() -> Unit)? = null,
) {
    if (selectedAccount == null) {
        return
    }

    val hazeState = rememberZashiFrostState()

    BlankBgScaffold(topBar = {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .zashiFrostedHeader(hazeState)
        ) {
            ZashiTopAppbar(
                title = null,
                state = zashiMainTopAppBarState,
                colors =
                    ZcashTheme.colors.topAppBarColors.copyColors(
                        containerColor = Color.Transparent
                    ),
                onBack = onBack
            )
        }
    }) { paddingValues ->
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .zashiFrostSource(hazeState)
        ) {
            SendMainContent(
                balanceWidgetState = balanceWidgetState,
                selectedAccount = selectedAccount,
                exchangeRateState = exchangeRateState,
                onBack = onBack,
                onCreateZecSend = onCreateZecSend,
                sendStage = sendStage,
                onQrScannerOpen = onQrScannerOpen,
                recipientAddressState = recipientAddressState,
                onRecipientAddressChange = onRecipientAddressChange,
                hasCameraFeature = hasCameraFeature,
                amountState = amountState,
                setAmountState = setAmountState,
                memoState = memoState,
                setMemoState = setMemoState,
                sendState = sendAddressBookState,
                onReviewLink = onReviewLink,
                onReviewMax = onReviewMax,
                modifier = Modifier.scaffoldPadding(paddingValues)
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun SendMainContent(
    balanceWidgetState: BalanceWidgetState,
    selectedAccount: WalletAccount,
    exchangeRateState: ExchangeRateState,
    onBack: () -> Unit,
    onCreateZecSend: (ZecSend) -> Unit,
    sendStage: SendStage,
    onQrScannerOpen: () -> Unit,
    recipientAddressState: RecipientAddressState,
    onRecipientAddressChange: (String) -> Unit,
    hasCameraFeature: Boolean,
    amountState: AmountState,
    setAmountState: (AmountState) -> Unit,
    memoState: MemoState,
    setMemoState: (MemoState) -> Unit,
    sendState: SendAddressBookState,
    onReviewLink: (() -> Unit)?,
    onReviewMax: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    SendForm(
        preparing = sendStage == SendStage.Proposing,
        balanceWidgetState = balanceWidgetState,
        selectedAccount = selectedAccount,
        recipientAddressState = recipientAddressState,
        exchangeRateState = exchangeRateState,
        onRecipientAddressChange = onRecipientAddressChange,
        amountState = amountState,
        setAmountState = setAmountState,
        memoState = memoState,
        setMemoState = setMemoState,
        onCreateZecSend = onCreateZecSend,
        onQrScannerOpen = onQrScannerOpen,
        hasCameraFeature = hasCameraFeature,
        sendState = sendState,
        onReviewLink = onReviewLink,
        onReviewMax = onReviewMax,
        modifier = modifier
    )

    if (sendStage is SendStage.SendFailure) {
        SendFailure(
            onConfirm = onBack
        )
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun SendForm(
    preparing: Boolean,
    balanceWidgetState: BalanceWidgetState,
    selectedAccount: WalletAccount,
    recipientAddressState: RecipientAddressState,
    exchangeRateState: ExchangeRateState,
    onRecipientAddressChange: (String) -> Unit,
    amountState: AmountState,
    setAmountState: (AmountState) -> Unit,
    memoState: MemoState,
    setMemoState: (MemoState) -> Unit,
    onCreateZecSend: (ZecSend) -> Unit,
    onQrScannerOpen: () -> Unit,
    hasCameraFeature: Boolean,
    sendState: SendAddressBookState,
    onReviewLink: (() -> Unit)?,
    onReviewMax: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .then(modifier),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(8.dp)

        BalanceWidget(
            state = balanceWidgetState
        )

        Spacer(24.dp)

        SendFormAddressTextField(
            hasCameraFeature = hasCameraFeature,
            onQrScannerOpen = onQrScannerOpen,
            recipientAddressState = recipientAddressState,
            acceptsLinks = onReviewLink != null,
            setRecipientAddress = onRecipientAddressChange,
            sendAddressBookState = sendState
        )

        if (recipientAddressState.isLink) {
            PaymentLinkAction(
                amountState, memoState, exchangeRateState, setAmountState, setMemoState, preparing, onReviewLink
            )
            if (amountState.readyForLink(memoState)) return@Column
        }

        AnimatedVisibility(visible = sendState.isHintVisible) {
            Column {
                Spacer(modifier = Modifier.height(8.dp))
                SendAddressBookHint(Modifier.fillMaxWidth())
            }
        }

        Spacer(Modifier.size(ZcashTheme.dimens.spacingDefault))

        val isMemoFieldAvailable =
            recipientAddressState.address.isEmpty() || recipientAddressState.isLink ||
                recipientAddressState.type is AddressType.Invalid ||
                (recipientAddressState.type is AddressType.Valid &&
                    !recipientAddressState.paymentType.isPublicRecipient)

        if (selectedAccount is co.electriccoin.zcash.ui.common.model.ViewOnlyAccount) {
            Text(stringResource(R.string.balance_spending_unavailable), style = ZashiTypography.textSm)
        }
        SendFormAmountTextField(
            amountState = amountState,
            imeAction =
                if (!isMemoFieldAvailable) {
                    ImeAction.Done
                } else {
                    ImeAction.Next
                },
            isTransparentOrTextRecipient = recipientAddressState.paymentType.isPublicRecipient,
            exchangeRateState = exchangeRateState,
            setAmountState = setAmountState,
            spendableShieldedBalance = selectedAccount.paymentBalance
        )

        Spacer(Modifier.size(ZcashTheme.dimens.spacingDefault))

        if (recipientAddressState.changedMemoRecipient(memoState)) {
            ChangedMemoRecipient(memoState.text, recipientAddressState.address, setMemoState)
            return@Column
        }
        SendMemoEditor(recipientAddressState, memoState, isMemoFieldAvailable, setMemoState)

        Spacer(
            modifier =
                Modifier.weight(1f)
        )

        Spacer(modifier = Modifier.height(28.dp))

        if (onReviewMax != null && recipientAddressState.type is AddressType.Valid) {
            ShieldedMaxButton(preparing, onReviewMax)
        }
        SendButton(
            preparing = preparing && (onReviewMax == null || !LocalBalancesAvailable.current),
            amountState = amountState,
            memoState = memoState,
            onCreateZecSend = onCreateZecSend,
            recipientAddressState = recipientAddressState,
            selectedAccount = selectedAccount,
        )
    }
}

@Composable
private fun SendMemoEditor(
    recipient: RecipientAddressState,
    memo: MemoState,
    available: Boolean,
    setMemo: (MemoState) -> Unit,
) {
    if (recipient.paymentType.isPublicRecipient && memo.hasDraft) {
        PublicMemoConflict { setMemo(MemoState.new("")) }
    } else {
        SendFormMemoTextField(
            memoState = memo,
            setMemoState = { edited ->
                val current = recipient.address.takeIf { recipient.type is AddressType.Valid }
                setMemo(edited.bind(memo.recipient ?: current))
            },
            isMemoFieldAvailable = available,
        )
    }
}

@Composable
internal fun ChangedMemoRecipient(text: String, address: String, setMemo: (MemoState) -> Unit) {
    Text(
        text = stringResource(R.string.send_changed_memo_recipient),
        color = ZashiColors.Text.textPrimary,
        style = ZashiTypography.textSm,
    )
    Text(text = text, color = ZashiColors.Text.textPrimary, style = ZashiTypography.textMd)
    ZashiTextButton(onClick = { setMemo(MemoState.new("")) }) {
        Text(stringResource(R.string.send_memo_discard))
    }
    ZashiTextButton(onClick = { setMemo(MemoState.new(text, address)) }) {
        Text(stringResource(R.string.send_memo_keep))
    }
}

@Composable
internal fun PublicMemoConflict(discard: () -> Unit) {
    Text(
        text = stringResource(R.string.send_public_memo_conflict),
        color = ZashiColors.Text.textPrimary,
        style = ZashiTypography.textSm,
    )
    ZashiTextButton(onClick = discard, enabled = true) {
        Text(stringResource(R.string.send_memo_discard))
    }
}

private fun AmountState.readyForLink(memo: MemoState) =
    value.isEmpty() && fiatValue.isEmpty() && !memo.hasDraft

@Composable
internal fun PaymentLinkAction(
    amount: AmountState,
    memo: MemoState,
    rate: ExchangeRateState,
    setAmount: (AmountState) -> Unit,
    setMemo: (MemoState) -> Unit,
    preparing: Boolean = false,
    review: (() -> Unit)?,
) {
    val empty = amount.readyForLink(memo)
    val hint = when {
        review == null -> R.string.send_address_only
        !empty -> R.string.send_link_conflict
        else -> R.string.send_link_check
    }
    Spacer(Modifier.height(12.dp))
    Text(text = stringResource(hint), style = ZashiTypography.textSm, color = ZashiColors.Text.textPrimary)
    if (review != null) {
        Spacer(Modifier.height(16.dp))
        ZashiButton(
            text = stringResource(if (empty) R.string.send_review_link else R.string.send_link_clear),
            isLoading = preparing && empty,
            enabled = !preparing || !empty,
            onClick = if (empty) review else {
                {
                    setAmount(AmountState.newFromZec("", "", false, rate))
                    setMemo(MemoState.new(""))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
fun ShieldedMaxButton(preparing: Boolean = false, onReview: () -> Unit) {
    // Even the presence of Max reveals that this wallet has spendable shielded funds.
    val visible = rememberUpdatedState(LocalBalancesAvailable.current)
    if (!visible.value) return
    ZashiButton(
        text = stringResource(R.string.private_max_review),
        onClick = { if (visible.value) onReview() },
        enabled = !preparing,
        isLoading = preparing,
        colors = ZashiButtonDefaults.secondaryColors(),
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
    )
}

private suspend fun RecipientAddressState.destination(): WalletAddress? =
    when (type) {
        AddressType.Shielded -> WalletAddress.Sapling.new(address)
        AddressType.Tex -> WalletAddress.Tex.new(address)
        AddressType.Transparent -> WalletAddress.Transparent.new(address)
        AddressType.Unified -> if (isPqOnly) WalletAddress.TPQ.new(address) else WalletAddress.Unified.new(address)
        is AddressType.Invalid, null -> null
    }

@Suppress("CyclomaticComplexMethod")
@Composable
fun SendButton(
    amountState: AmountState,
    memoState: MemoState,
    onCreateZecSend: (ZecSend) -> Unit,
    recipientAddressState: RecipientAddressState,
    selectedAccount: WalletAccount,
    preparing: Boolean = false,
) {
    val scope = rememberCoroutineScope()

    val amount = (amountState as? AmountState.Valid)?.zatoshi
    val pqError = if (recipientAddressState.isPqOnly) pqRecipientError(selectedAccount, amount) else null
    if (recipientAddressState.isPqOnly) {
        Text(
            text = stringResource(pqError ?: R.string.private_pq_public),
            style = ZashiTypography.textSm,
            color = ZashiColors.Text.textPrimary,
        )
        Spacer(Modifier.height(8.dp))
    }
    val reviewMemo =
        recipientAddressState.reviewMemo(amount, memoState)
    val sendButtonEnabled =
        recipientAddressState.type is AddressType.Valid &&
            recipientAddressState.address.isNotEmpty() &&
            amountState is AmountState.Valid &&
            amountState.value.getValue().isNotBlank() &&
            selectedAccount.canSpend(amountState.zatoshi) == true &&
            pqError == null && reviewMemo != null

    ZashiButton(
        onClick = {
            scope.launch {
                if (!sendButtonEnabled || preparing) return@launch
                val destination = recipientAddressState.destination() ?: return@launch
                onCreateZecSend(ZecSend(destination, amountState.zatoshi, Memo(reviewMemo), null))
            }
        },
        text = stringResource(id = co.electriccoin.zcash.ui.design.R.string.send_review),
        enabled = sendButtonEnabled && !preparing,
        isLoading = preparing,
        modifier =
            Modifier
                .testTag(SendTag.SEND_FORM_BUTTON)
                .fillMaxWidth()
    )
}

@Suppress("LongMethod")
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SendFormAddressTextField(
    sendAddressBookState: SendAddressBookState,
    hasCameraFeature: Boolean,
    onQrScannerOpen: () -> Unit,
    recipientAddressState: RecipientAddressState,
    setRecipientAddress: (String) -> Unit,
    acceptsLinks: Boolean = false,
) {
    val focusManager = LocalFocusManager.current
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val scope = rememberCoroutineScope()

    Column(
        modifier =
            Modifier
                // Animate error show/hide
                .animateContentSize()
                // Scroll TextField above ime keyboard
                .bringIntoViewRequester(bringIntoViewRequester)
    ) {
        Text(
            text = stringResource(id = R.string.send_to),
            color = ZashiColors.Inputs.Default.label,
            style = ZashiTypography.textMd
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

        val recipientAddressValue = recipientAddressState.address
        val recipientAddressError =
            if (
                recipientAddressValue.isNotEmpty() &&
                recipientAddressState.type is AddressType.Invalid
            ) {
                stringResource(
                    if (recipientAddressState.checkUnavailable) R.string.contact_error_addressCheckUnavailable
                    else R.string.send_error_invalidAddress
                )
            } else {
                null
            }

        ZashiTextField(
            singleLine = true,
            maxLines = 1,
            value = recipientAddressValue,
            onValueChange = {
                setRecipientAddress(it)
            },
            modifier =
                Modifier
                    .fillMaxWidth()
                    .onFocusEvent { focusState ->
                        if (focusState.isFocused) {
                            scope.launch {
                                bringIntoViewRequester.bringIntoView()
                            }
                        }
                    },
            error = recipientAddressError,
            textStyle = ZashiTypography.textMd.copy(fontFamily = RobotoMonoFontFamily),
            placeholder = {
                Text(
                    text = stringResource(
                        if (acceptsLinks) R.string.send_address_or_link else R.string.send_addressPlaceholder
                    ),
                    style = ZashiTypography.textMd,
                    color = ZashiColors.Inputs.Default.text
                )
            },
            suffix = {
                val addressBookInteractionSource = remember { MutableInteractionSource() }
                Row(verticalAlignment = Alignment.Top) {
                    Image(
                        modifier = Modifier
                            .pressMorph(addressBookInteractionSource)
                            .clickable(
                                onClick = sendAddressBookState.onButtonClick,
                                role = Role.Button,
                                indication = ripple(radius = 4.dp),
                                interactionSource = addressBookInteractionSource
                            ).testTag(SendTag.SEND_ADDRESS_BOOK_BUTTON).size(48.dp).padding(6.dp),
                        painter = painterResource(sendAddressBookState.mode.icon),
                        contentDescription = stringResource(sendAddressBookState.mode.contentDescription),
                    )

                    val scannerInteractionSource = remember { MutableInteractionSource() }
                    Image(
                        modifier = Modifier
                            .pressMorph(scannerInteractionSource)
                            .clickable(
                                onClick = onQrScannerOpen,
                                role = Role.Button,
                                indication = ripple(radius = 4.dp),
                                interactionSource = scannerInteractionSource
                            ).testTag(
                                if (hasCameraFeature) SendTag.SEND_SCAN_BUTTON else SendTag.SEND_IMPORT_BUTTON
                            ).size(48.dp).padding(6.dp),
                        painter = painterResource(R.drawable.qr_code_icon),
                        contentDescription = stringResource(
                            if (hasCameraFeature) R.string.send_scan_content_description
                            else R.string.scan_open_qr_image
                        ),
                    )
                }
            },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next
                ),
            keyboardActions =
                KeyboardActions(
                    onNext = {
                        focusManager.moveFocus(FocusDirection.Next)
                    }
                ),
        )
        if (recipientAddressState.checkUnavailable) {
            ZashiTextButton(onClick = { setRecipientAddress(recipientAddressValue) }) {
                Text(stringResource(R.string.send_check_again))
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SendFormAmountTextField(
    amountState: AmountState,
    imeAction: ImeAction,
    isTransparentOrTextRecipient: Boolean,
    exchangeRateState: ExchangeRateState,
    setAmountState: (AmountState) -> Unit,
    spendableShieldedBalance: Zatoshi?,
    enabled: Boolean = true,
    roundForSend: Boolean = true,
) {
    val focusManager = LocalFocusManager.current

    val context = LocalContext.current

    val zcashCurrency = ZcashCurrency.getLocalizedName(context)

    val amountError =
        when (amountState) {
            is AmountState.Invalid -> {
                if (amountState.value.isEmpty()) {
                    null
                } else {
                    stringResource(id = R.string.send_error_invalidAmount)
                }
            }

            is AmountState.Valid -> {
                if (spendableShieldedBalance != null && spendableShieldedBalance < amountState.zatoshi) {
                    stringResource(id = R.string.sheet_insufficientBalance_title)
                } else {
                    null
                }
            }
        }

    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    Column(
        modifier =
            Modifier
                // Animate error show/hide
                .animateContentSize()
                // Scroll TextField above ime keyboard
                .bringIntoViewRequester(bringIntoViewRequester)
    ) {
        Text(
            text = stringResource(id = R.string.send_amount),
            color = ZashiColors.Inputs.Default.label,
            style = ZashiTypography.textMd
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

        Row(
            modifier = Modifier.fillMaxWidth()
        ) {
            ZashiTextField(
                singleLine = true,
                isEnabled = enabled,
                maxLines = 1,
                value = amountState.value.getString(context),
                onValueChange = { newValue ->
                    setAmountState(
                        AmountState.newFromZec(
                            value = newValue,
                            fiatValue = "",
                            isTransparentOrTextRecipient = isTransparentOrTextRecipient,
                            exchangeRateState = exchangeRateState,
                        )
                    )
                },
                modifier = Modifier.weight(1f),
                innerModifier =
                    ZashiTextFieldDefaults
                        .innerModifier
                        .testTag(SendTag.SEND_AMOUNT_FIELD),
                error = amountError,
                placeholder = {
                    Text(
                        text =
                            stringResource(
                                id = R.string.send_amount_hint,
                                zcashCurrency
                            ),
                        style = ZashiTypography.textMd,
                        color = ZashiColors.Inputs.Default.text
                    )
                },
                keyboardOptions =
                    KeyboardOptions(
                        keyboardType = KeyboardType.Decimal,
                        imeAction = imeAction
                    ),
                keyboardActions =
                    KeyboardActions(
                        onDone = {
                            focusManager.clearFocus(true)
                        },
                        onNext = {
                            focusManager.moveFocus(FocusDirection.Down)
                        }
                    ),
                prefix = {
                    Image(
                        painter = painterResource(R.drawable.ic_send_zashi),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(color = ZashiColors.Inputs.Default.text),
                    )
                }
            )

            if (exchangeRateState is ExchangeRateState.Data) {
                Spacer(modifier = Modifier.width(12.dp))
                Image(
                    modifier = Modifier.padding(top = 12.dp),
                    painter = painterResource(id = R.drawable.ic_send_convert),
                    contentDescription = null,
                    colorFilter = ColorFilter.tint(color = ZcashTheme.colors.secondaryColor),
                )
                Spacer(modifier = Modifier.width(12.dp))
                ZashiTextField(
                    singleLine = true,
                    maxLines = 1,
                    isEnabled = enabled && exchangeRateState.usableConversion() != null,
                    value = amountState.fiatValue.getString(context),
                    error =
                        if (amountState.hasInvalidFiatInput(exchangeRateState)) {
                            stringResource(id = R.string.send_error_invalidAmount)
                        } else {
                            null
                        },
                    onValueChange = { newValue ->
                        setAmountState(
                            AmountState.newFromFiat(
                                fiatValue = newValue,
                                isTransparentOrTextRecipient = isTransparentOrTextRecipient,
                                exchangeRateState = exchangeRateState,
                                roundForSend = roundForSend,
                            )
                        )
                    },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        ZashiAutoSizeText(
                            text = stringResByFiatDisplayName(exchangeRateState.expectedCurrency).getValue(),
                            style = ZashiTypography.textMd,
                            color = LocalContentColor.current,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    keyboardOptions =
                        KeyboardOptions(
                            keyboardType = KeyboardType.Decimal,
                            imeAction = imeAction
                        ),
                    keyboardActions =
                        KeyboardActions(
                            onDone = {
                                focusManager.clearFocus(true)
                            },
                            onNext = {
                                focusManager.moveFocus(FocusDirection.Down)
                            }
                        ),
                    prefix = {
                        Text(
                            text = exchangeRateState.expectedCurrency.symbol,
                            color =
                                if (exchangeRateState.usableConversion() != null) {
                                    ZashiColors.Inputs.Default.text
                                } else {
                                    ZashiColors.Inputs.Disabled.text
                                },
                            style = ZashiTypography.textLg,
                            fontWeight = FontWeight.Bold
                        )
                    }
                )
            }
        }
        if ((amountState as? AmountState.Valid)?.rounded == true) {
            Text(
                text = amountState.roundedFiatEstimate(context, exchangeRateState)?.getValue()
                    ?: stringResource(R.string.send_roundedAmount),
                color = ZashiColors.Text.textSecondary,
                style = ZashiTypography.textSm,
            )
        }
    }
}

@Suppress("LongMethod")
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SendFormMemoTextField(
    isMemoFieldAvailable: Boolean,
    memoState: MemoState,
    setMemoState: (MemoState) -> Unit,
    enabled: Boolean = true,
) {
    val bringIntoViewRequester = remember { BringIntoViewRequester() }

    Column(
        modifier =
            Modifier
                // Animate error show/hide
                .animateContentSize()
                // Scroll TextField above ime keyboard
                .bringIntoViewRequester(bringIntoViewRequester)
    ) {
        Text(
            text = stringResource(id = R.string.send_message),
            color = ZashiColors.Inputs.Default.label,
            style = ZashiTypography.textMd
        )

        Spacer(modifier = Modifier.height(ZcashTheme.dimens.spacingSmall))

        ZashiTextField(
            minLines = if (isMemoFieldAvailable) 4 else 1,
            isEnabled = isMemoFieldAvailable && enabled,
            value =
                if (isMemoFieldAvailable) {
                    memoState.text
                } else {
                    ""
                },
            error = if (memoState is MemoState.Correct) null else "",
            onValueChange = {
                setMemoState(MemoState.new(it))
            },
            keyboardOptions =
                KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Default,
                    capitalization = KeyboardCapitalization.Sentences
                ),
            placeholder = {
                if (isMemoFieldAvailable) {
                    Text(
                        text = stringResource(id = R.string.send_memoPlaceholder),
                        style = ZashiTypography.textMd,
                        color = ZashiColors.Inputs.Default.text
                    )
                } else {
                    Text(
                        text = stringResource(R.string.send_info_memo),
                        style = ZashiTypography.textSm,
                        color = ZashiColors.Utility.Gray.utilityGray700
                    )
                }
            },
            leadingIcon =
                if (isMemoFieldAvailable) {
                    null
                } else {
                    {
                        Image(
                            painter = painterResource(id = R.drawable.ic_confirmation_message_info),
                            contentDescription = null,
                            colorFilter = ColorFilter.tint(ZashiColors.Utility.Gray.utilityGray500)
                        )
                    }
                },
            colors =
                if (isMemoFieldAvailable) {
                    ZashiTextFieldDefaults.defaultColors()
                } else {
                    ZashiTextFieldDefaults.defaultColors(
                        disabledTextColor = ZashiColors.Inputs.Disabled.text,
                        disabledHintColor = ZashiColors.Inputs.Disabled.hint,
                        disabledBorderColor = Color.Unspecified,
                        disabledContainerColor = ZashiColors.Inputs.Disabled.bg,
                        disabledPlaceholderColor = ZashiColors.Inputs.Disabled.text,
                    )
                },
            innerModifier = ZashiTextFieldDefaults.innerModifier.testTag(SendTag.SEND_MEMO_FIELD),
            modifier = Modifier.fillMaxWidth(),
        )

        if (isMemoFieldAvailable && memoState.needsReplacement) {
            Text(
                text = stringResource(R.string.send_memo_notRestored),
                color = ZashiColors.Inputs.Filled.required,
                style = ZashiTypography.textSm,
            )
            ZashiTextButton(onClick = { setMemoState(MemoState.new("")) }, enabled = enabled) {
                Text(stringResource(R.string.send_memo_discard))
            }
        } else if (isMemoFieldAvailable) {
            Text(
                text =
                    stringResource(
                        id = R.string.send_memo_bytes_counter,
                        Memo.MAX_MEMO_LENGTH_BYTES - memoState.byteSize,
                        Memo.MAX_MEMO_LENGTH_BYTES
                    ),
                color =
                    if (memoState is MemoState.Correct) {
                        ZashiColors.Inputs.Default.hint
                    } else {
                        ZashiColors.Inputs.Filled.required
                    },
                textAlign = TextAlign.End,
                style = ZashiTypography.textSm,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(top = ZcashTheme.dimens.spacingTiny)
            )
        }
    }
}

@Composable
@Preview("SendFailure")
private fun PreviewSendFailure() {
    ZcashTheme {
        BlankSurface {
            SendFailure(
                onConfirm = {}
            )
        }
    }
}

@Composable
private fun SendFailure(
    onConfirm: () -> Unit,
    modifier: Modifier = Modifier
) {
    AppAlertDialog(
        title = stringResource(id = R.string.send_alert_failure_title),
        text = {
            Text(
                text = stringResource(id = R.string.send_dialog_error_text),
                color = ZcashTheme.colors.textPrimary,
            )
        },
        confirmButtonText = stringResource(id = co.electriccoin.zcash.ui.design.R.string.general_ok),
        onConfirmButtonClick = onConfirm,
        modifier = modifier
    )
}
