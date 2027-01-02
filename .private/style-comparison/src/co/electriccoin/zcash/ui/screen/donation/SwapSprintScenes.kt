package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.asImageBitmap
import co.electriccoin.zcash.ui.common.usecase.depositImage
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportView
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportState
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailView
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailState
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryItem
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityStateFixture
import cash.z.ecc.android.sdk.model.FiatCurrency
import cash.z.ecc.android.sdk.model.FiatCurrencyConversion
import cash.z.ecc.sdk.type.ZcashCurrency
import co.electriccoin.zcash.ui.common.wallet.ExchangeRateState
import co.electriccoin.zcash.ui.screen.request.model.*
import co.electriccoin.zcash.ui.screen.request.view.RequestView
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.common.model.IndependentPriceCheck
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.model.SwapStatus
import co.electriccoin.zcash.ui.design.component.*
import co.electriccoin.zcash.ui.design.util.*
import co.electriccoin.zcash.ui.screen.swap.quote.*
import co.electriccoin.zcash.ui.screen.swap.orconfirmation.*
import co.electriccoin.zcash.ui.screen.transactiondetail.*
import co.electriccoin.zcash.ui.screen.transactiondetail.info.SendSwapState

/** Inert synthetic scenes for review; no wallet/network dependencies or approval actions. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SwapSprintScene(screen: String, onBack: () -> Unit, appBar: ZashiMainTopAppBarState): Boolean {
    val zec = SwapTokenAmountState(stringRes("0.01"), stringRes("$0.40"), stringRes("ZEC"), stringRes("Zcash"), imageRes(R.drawable.ic_zec_round_full), imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded))
    val btc = SwapTokenAmountState(stringRes("0.000004"), stringRes("$0.39"), stringRes("BTC"), stringRes("Bitcoin"), imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc), imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc))
    when (screen) {
        "swap-share-card" -> {
            val caption = androidx.compose.ui.res.stringResource(
                R.string.swap_to_zec_share_text, "0.12123456", "BTC", "Bitcoin", "ZEC", "0.12", "2030-01-01 12:30:00",
            )
            val image = androidx.compose.runtime.remember(caption) {
                val bits = JvmQrCodeGenerator.generate(
                    data = "synthetic-deposit-address-for-test-only", sizePixels = 1280,
                )
                val qr = AndroidQrCodeImageGenerator.generate(
                    bits, 1280, android.graphics.Color.WHITE, android.graphics.Color.BLACK,
                )
                depositImage(qr, caption).asImageBitmap()
            }
            androidx.compose.foundation.Image(image, caption, Modifier.fillMaxSize())
        }
        "swap-help", "swap-help-hidden" -> androidx.compose.runtime.CompositionLocalProvider(
            co.electriccoin.zcash.ui.design.theme.balances.LocalBalancesAvailable provides !screen.endsWith("-hidden")
        ) {
            SwapSupportView(
                SwapSupportState(
                    title = stringRes(R.string.reportSwap_title),
                    message = stringRes(R.string.reportSwap_msg),
                    reportIssueButton = ButtonState(text = stringRes(R.string.reportSwap_report), onClick = {}),
                    failed = false,
                    copyAddress = {},
                    openSupport = {},
                    onBack = onBack,
                ),
            )
        }
        "viewing-account" -> VKDetailView(VKDetailState.preview.copy(onBack = onBack))
        "qr-file-check" -> CheckQrHandoff()
        "activity-filters" -> {
            co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFiltersView(
                co.electriccoin.zcash.ui.screen.transactionfilters.fixture.TransactionFiltersStateFixture.new()
            )
        }
        "activity-dates" -> co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryView(
            state = co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryState.Data(
                onBack, IconButtonState(icon = R.drawable.ic_transaction_filters, onClick = {}),
                items = listOf(
                    ActivityHistoryItem.Header(stringRes(R.string.activity_date_unknown)),
                    ActivityHistoryItem.Activity(
                        ActivityStateFixture.new().copy(
                            title = stringRes(R.string.transaction_sent), subtitle = null,
                            value = stringRes("- 0.1 ZEC").withStyle(), smallIcon = null, isUnread = false,
                        )
                    ),
                    ActivityHistoryItem.Header(stringRes(java.time.YearMonth.of(2027, 1))),
                    ActivityHistoryItem.Activity(
                        ActivityStateFixture.new().copy(
                            title = stringRes(R.string.transaction_sent),
                            subtitle = co.electriccoin.zcash.ui.design.util.stringResByDateTime(
                                java.time.ZonedDateTime.parse("2027-01-02T14:52:00Z"), useFullFormat = true
                            ),
                            value = stringRes("- 0.15 ZEC").withStyle(), smallIcon = null, isUnread = false,
                        )
                    ),
                )
            ),
            search = TextFieldState(stringRes("")) {},
            mainAppBarState = appBar,
        )
        "activity-warnings" -> {
            BlankSurface(Modifier.fillMaxSize()) {
                androidx.compose.foundation.layout.Column(Modifier.statusBarsPadding().padding(24.dp)) {
                    for ((label, amount) in listOf(
                        R.string.swapAndPay_status_incompleteDeposit to "12,345,678.12345678 USDC",
                        R.string.private_payout_unconfirmed to "0.12345678 ZEC",
                        R.string.swapStatus_paid to "0.01 ZEC",
                    )) {
                        co.electriccoin.zcash.ui.screen.transactionhistory.Activity(
                            ActivityStateFixture.new().copy(
                                title = stringRes(label), value = stringRes(amount).withStyle(),
                                subtitle = stringRes("10:45"), isShielded = false, isUnread = false,
                                bigIcon = if (label == R.string.swapStatus_paid) R.drawable.ic_transaction_paid
                                    else R.drawable.ic_transaction_send_pending,
                            )
                        )
                    }
                }
            }
        }
        "receive-qr-public", "receive-qr-shielded", "receive-qr-view", "ledger-qr", "keystone-public" -> {
            val public = screen == "receive-qr-public" || screen == "keystone-public"
            val address = androidx.compose.runtime.produceState<cash.z.ecc.android.sdk.model.WalletAddress?>(null) {
                value = if (public) {
                    cash.z.ecc.android.sdk.model.WalletAddress.Transparent.new("t1" + "7".repeat(29) + "last")
                } else {
                    cash.z.ecc.android.sdk.model.WalletAddress.Unified.new("u1" + "abcde".repeat(34) + "last")
                }
            }.value ?: return true
            co.electriccoin.zcash.ui.screen.qrcode.QrCodeView(
                state = co.electriccoin.zcash.ui.screen.qrcode.QrCodeState.Prepared(
                    title = stringRes(
                        when (screen) {
                            "ledger-qr" -> R.string.accounts_ledger_shieldedAddress
                            "keystone-public" -> R.string.accounts_keystone_transparentAddress
                            else -> if (public) R.string.accounts_zashi_transparentAddress
                                else R.string.accounts_zashi_shieldedAddress
                        }
                    ),
                    walletAddress = address,
                    receiverNotice = if (screen == "receive-qr-view") {
                        stringRes(R.string.receive_named_notice, stringRes("Savings"), stringRes(
                            "View only. You can track payments here, but you can’t spend them from this account."
                        ))
                    } else null,
                    onAddressCopy = {}, onQrCodeShare = {},
                ),
                snackbarHostState = androidx.compose.material3.SnackbarHostState(),
                onBack = onBack,
            )
        }
        "request-share", "request-share-memo", "request-too-long" -> {
            val address = "u1synthetic" + "1234567890".repeat(12) + "example"
            val destination = androidx.compose.runtime.produceState<cash.z.ecc.android.sdk.model.WalletAddress?>(null) {
                value = cash.z.ecc.android.sdk.model.WalletAddress.Unified.new(address)
            }.value ?: return true
            if (screen == "request-too-long") {
                RequestView(
                    state = RequestState.Memo(
                        icon = co.electriccoin.zcash.ui.design.util.imageRes(R.drawable.ic_zec_round_full),
                        request = Request(
                            AmountState("1", RequestCurrency.ZEC, true),
                            MemoState.new("Payment ".repeat(65), "1"),
                            QrCodeState("", "1", ""),
                        ),
                        walletAddress = destination,
                        zcashCurrency = ZcashCurrency.ZEC,
                        onMemo = {}, onDone = {}, onBack = {},
                    ),
                    snackbarHostState = androidx.compose.material3.SnackbarHostState(),
                )
                return true
            }
            val memo = if (screen == "request-share-memo") "Lunch" else ""
            val link = "zcash:$address?amount=1" + if (memo.isEmpty()) "" else "&memo=THVuY2g"
            RequestView(
                state = RequestState.QrCode(
                    accountName = stringRes("Savings"),
                    icon = R.drawable.ic_zec_qr_shielded,
                    request = Request(
                        AmountState("1", RequestCurrency.ZEC, true),
                        MemoState.new(memo, "1"),
                        QrCodeState(link, "1", memo),
                    ),
                    walletAddress = destination,
                    onQrCodeShare = {}, onSharePaymentLink = {}, onCopyPaymentLink = {},
                    onBack = onBack, onClose = onBack, zcashCurrency = ZcashCurrency.ZEC,
                ),
                snackbarHostState = androidx.compose.material3.SnackbarHostState(),
            )
        }
        "request-precision", "request-limit", "request-length", "fiat-request-rounded", "fiat-request-exact" -> {
            val draft = when (screen) {
                "request-precision" -> AmountState("1.000000009", RequestCurrency.ZEC, false)
                "request-length" -> AmountState("1234567890123456789", RequestCurrency.FIAT, false, FiatCurrency.USD)
                "request-limit" -> AmountState("21000001", RequestCurrency.ZEC, true)
                else -> AmountState("1", RequestCurrency.FIAT, true, FiatCurrency.USD)
            }
            val price = if (screen == "fiat-request-rounded") 300.0 else 100.0
            val rate = FiatCurrencyConversion(kotlin.time.Clock.System.now(), price, FiatCurrency.USD)
            RequestView(
                state = RequestState.Amount(
                    request = Request(
                        draft,
                        MemoState.Valid("", 0, ""),
                        QrCodeState("", "", ""),
                    ),
                    exchangeRateState = ExchangeRateState.Data(
                        isLoading = false, currencyConversion = rate, onRefresh = {}
                    ),
                    zcashCurrency = ZcashCurrency.ZEC,
                    canContinue = draft.validZecAmount(rate) != null,
                    onAmount = {}, onSwitch = {}, onBack = onBack, onDone = {}
                ),
                snackbarHostState = androidx.compose.material3.SnackbarHostState(),
            )
        }
        "deposit-review", "deposit-fund", "sprint-mapper-crosspay", "sprint-mapper-missing", "price-normal" -> {
            val now = kotlin.time.Clock.System.now()
            val account = co.electriccoin.zcash.ui.common.model.ZodlAccount(
                sdkAccount = cash.z.ecc.android.sdk.model.Account.new(cash.z.ecc.android.sdk.model.AccountUuid.new(ByteArray(16))),
                unifiedAddress = "synthetic", transparentAddress = "synthetic", saplingAddress = "synthetic",
                orchardBalance = null, saplingBalance = null, ironwoodBalance = null, transparentBalance = null, isSelected = true,
            )
            val origin = co.electriccoin.zcash.ui.common.model.near.NearSwapAsset(
                tokenTicker = "ZEC", tokenName = stringRes("Zcash"), tokenIcon = zec.bigIcon,
                usdPrice = java.math.BigDecimal("100"), assetId = "synthetic-zec", decimals = 8,
                blockchain = co.electriccoin.zcash.ui.common.model.SwapBlockchain("zec", stringRes("Zcash"), requireNotNull(zec.smallIcon)),
            )
            val destination = origin.copy(tokenTicker = "BTC", tokenName = stringRes("Bitcoin"), tokenIcon = btc.bigIcon,
                assetId = "synthetic-btc", blockchain = co.electriccoin.zcash.ui.common.model.SwapBlockchain("btc", stringRes("Bitcoin"), requireNotNull(btc.smallIcon)))
            val deposit = screen.startsWith("deposit-")
            val quote = object : co.electriccoin.zcash.ui.common.model.SwapQuote {
                override val originAsset = if (deposit) destination else origin
                override val destinationAsset = if (deposit) origin else destination
                override val depositAddress = co.electriccoin.zcash.ui.common.model.DynamicSwapAddress("bc1" + "sample".repeat(6) + "end")
                override val destinationAddress = co.electriccoin.zcash.ui.common.model.DynamicSwapAddress("bc1" + "destination".repeat(4) + "end")
                override val refundAddress = co.electriccoin.zcash.ui.common.model.DynamicSwapAddress(
                    "bc1" + "refund".repeat(6) + "end"
                )
                override val provider = "synthetic"
                override val minimumAmountIn = if (deposit) java.math.BigDecimal("0.09950000") else null
                override val minimumAmountOut = if (deposit) java.math.BigDecimal("0.00013100") else null
                override val mode = if (deposit) SwapMode.FLEX_INPUT else if (screen == "price-normal") SwapMode.EXACT_INPUT else SwapMode.EXACT_OUTPUT
                override val amountIn = java.math.BigDecimal("10000000")
                override val amountInFormatted = java.math.BigDecimal("0.1")
                override val amountInUsd = java.math.BigDecimal("10")
                override val amountOut = java.math.BigDecimal("13157")
                override val amountOutFormatted = java.math.BigDecimal("0.00013157")
                override val amountOutUsd = if (screen == "sprint-mapper-missing") java.math.BigDecimal.ZERO else java.math.BigDecimal("9.85")
                override val inputAllowance = java.math.BigDecimal("0.0005")
                override val affiliateFee = java.math.BigDecimal.ZERO
                override val affiliateFeeUsd = java.math.BigDecimal.ZERO
                override val timestamp = now
                override val deadline = now + kotlin.time.Duration.parse("3m")
                override val slippage = java.math.BigDecimal("0.5")
            }
            val priceCheck = if (screen == "price-normal") {
                IndependentPriceCheck.Compared(java.math.BigDecimal("-2.50"), Long.MAX_VALUE)
            } else {
                null
            }
            if (screen == "deposit-fund") {
                ORSwapConfirmationView(
                    ORSwapConfirmationState(
                        onBack = onBack,
                        info = IconButtonState(R.drawable.ic_info) {},
                        bigIcon = btc.bigIcon,
                        smallIcon = requireNotNull(btc.smallIcon),
                        amount = stringRes("0.1"),
                        amountFiat = stringRes("$10"),
                        onAmountClick = {},
                        qr = quote.depositAddress.address,
                        copyButton = BigIconButtonState(stringRes("Copy"), R.drawable.ic_copy) {},
                        shareButton = BigIconButtonState(stringRes("Share QR"), R.drawable.ic_qr_code_other) {},
                        footer = stringRes("BTC · Bitcoin").withStyle(),
                        primaryButton = ButtonState(stringRes(R.string.swapToZec_sentTheFunds)),
                        minimumDeposit = quote.minimumDepositInfo(),
                    )
                )
            } else SwapQuoteView(
                SwapQuoteVMMapper().createState(SwapQuoteInternalState(null, quote, account), onBack, {}, {}, priceCheck)
            )
        }
        "sprint-incoming", "sprint-missing", "sprint-long" -> {
            val incoming = screen == "sprint-incoming"
            val missing = screen == "sprint-missing"
            val long = screen == "sprint-long"
            val from = if (incoming) btc.copy(fiatAmount = stringRes("$0.40")) else zec
            val to = if (incoming) zec.copy(fiatAmount = stringRes("$0.39")) else btc
            SwapQuoteView(SwapQuoteState.Success(
                title = stringRes("Review quote"), rotateIcon = false,
                from = if (long) from.copy(amount = stringRes("123456.12345678"), fiatAmount = stringRes("$4,938,244.94")) else from,
                to = to.copy(
                    amount = if (long) stringRes("47.12345678") else to.amount,
                    fiatAmount = if (missing) stringRes(R.string.private_quote_estimate_unavailable) else if (long) stringRes("$4,888,862.49") else to.fiatAmount,
                    valueDifference = if (missing) null else QuoteValueDifferenceState(
                        stringRes(if (long) "-1.00%" else if (incoming) "-2.50%" else "-3.47%"),
                        stringRes(if (incoming) R.string.private_value_difference_external else R.string.private_value_difference_known), true,
                    ),
                ),
                items = if (incoming) emptyList() else listOf(
                    SwapQuoteInfoItem(stringRes("Pay to"), styledStringResource("Synthetic destination")),
                    SwapQuoteInfoItem(stringRes(R.string.private_wallet_transaction_fee), styledStringResource("0.0001 ZEC")),
                ),
                amount = SwapQuoteInfoItem(stringRes(if (incoming) "Amount to send" else "Total ZEC to spend"), styledStringResource(if (incoming) "0.000004 BTC" else if (long) "123456.12355678 ZEC" else "0.0101 ZEC")),
                primaryButton = ButtonState(stringRes("Confirm"), onClick = {}),
                infoText = if (incoming) stringRes("Minimum received: 0.0097 ZEC") else null,
                onBack = onBack,
            ))
        }
        "sprint-refund-conflict",
        "sprint-refund", "sprint-no-refund", "sprint-full-refund", "sprint-multiple-links", "sprint-refresh" -> {
            val conflict = screen == "sprint-refund-conflict"
            val refreshing = screen == "sprint-refresh"
            val refunded = screen == "sprint-full-refund" || refreshing
            TransactionDetailView(
                state = TransactionDetailState(
                    onBack = onBack, bookmarkButton = null,
                    header = TransactionDetailHeaderState(
                        if (refunded) stringRes(R.string.private_original_payment) else stringRes("Paid"),
                        stringRes("0.0101"), listOf(imageRes(R.drawable.ic_transaction_received)),
                    ),
                    info = SendSwapState(
                        diagnostics = if (conflict) {
                            ButtonState(text = stringRes(R.string.reportSwap_title), onClick = {})
                        } else null,
                        refundWarning = if (conflict) {
                            co.electriccoin.zcash.ui.common.mapper.refundConflictMessage()
                        } else null,
                        status = if (refunded) SwapStatus.REFUNDED else SwapStatus.SUCCESS,
                        isSavedStatus = refreshing,
                        message = null, quoteHeader = SwapQuoteHeaderState(
                            if (conflict || screen == "sprint-refund" || screen == "sprint-multiple-links") {
                                zec.copy(amount = stringRes("0.0098"), fiatAmount = stringRes("$0.392"))
                            } else zec,
                            btc,
                        ),
                        depositAddress = stringRes("Synthetic deposit").withStyle(), totalFees = stringRes("0.0001 ZEC"),
                        recipientAddress = co.electriccoin.zcash.ui.design.util.stringResByAddress(
                            "demoRecipient" + "1234567890".repeat(5) + "end789",
                            co.electriccoin.zcash.ui.design.util.Ellipsize.NONE
                        ),
                        transactionId = stringRes("abab…abab"),
                        refundedAmount = if (screen == "sprint-no-refund") null else stringRes(if (refunded) "0.01 ZEC" else "0.0002 ZEC"),
                        onTransactionIdClick = {}, onRecipientAddressClick = {},
                        maxSlippage = stringRes("0.5%"), note = null, isSlippageRealized = true,
                        isPending = false, completedTimestamp = stringRes("8 November 2026, 12:00"),
                    ),
                    errorFooter = null,
                    infoFooter = if (refreshing) stringRes(R.string.private_swap_refreshing) else null,
                    primaryButton = if (conflict) {
                        ButtonState(text = stringRes(R.string.private_refresh_swap), onClick = {})
                    } else null,
                    secondaryButton = null,
                    explorerLinks = listOf(TransactionExplorerLink(stringRes("ZEC deposit"), "ab".repeat(32), {})) +
                        (if (refunded) emptyList() else listOf(TransactionExplorerLink(stringRes("Bitcoin payment"), "cd".repeat(32), {}))) +
                        if (screen == "sprint-multiple-links") listOf(TransactionExplorerLink(stringRes("Bitcoin payment"), "ef".repeat(32), {})) else emptyList(),
                ), mainAppBarState = appBar,
            )
        }
        "conversion-unset", "conversion-saving" ->
            co.electriccoin.zcash.ui.screen.exchangerate.settings.ExchangeRateSettingsView(
            co.electriccoin.zcash.ui.screen.exchangerate.settings.ExchangeRateSettingsState(
                isOptedIn = co.electriccoin.zcash.ui.screen.exchangerate.settings.SimpleCheckboxState(
                    screen == "conversion-saving", {}
                ),
                isOptedOut = co.electriccoin.zcash.ui.screen.exchangerate.settings.SimpleCheckboxState(false, {}),
                currencyField = null,
                saveButton = if (screen == "conversion-saving") {
                    ButtonState(stringRes(R.string.choose_server_saving), isEnabled = false, isLoading = true)
                } else {
                    ButtonState(stringRes(R.string.currencyConversion_saveBtn), isEnabled = false, onClick = {})
                },
                onBack = onBack,
            )
        )
        "conversion-skip" -> co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInView(
            co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInState(null, {}, onBack, {}, false)
        )
        "tor-choice", "tor-saving", "tor-unset" -> co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsView(
            co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsState(
                false.takeUnless { screen == "tor-unset" }, {}, onBack, true.takeIf { screen == "tor-saving" }
            )
        )
        "tor-intro", "tor-skipping" -> co.electriccoin.zcash.ui.screen.tor.optin.TorOptInView(
            co.electriccoin.zcash.ui.screen.tor.optin.TorOptInState({}, onBack, {}, false.takeIf { screen == "tor-skipping" })
        )
        "tor-restore" -> co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorView(
            co.electriccoin.zcash.ui.screen.restore.tor.RestoreTorState(
                blockHeight = 3_200_000L,
                checkbox = CheckboxState(
                    title = stringRes(R.string.torSettingsSheet_title),
                    subtitle = stringRes(R.string.torSettingsSheet_desc),
                    isChecked = false, onClick = {},
                ),
                primary = ButtonState(stringRes(R.string.root_existingWallet_restore)),
                secondary = ButtonState(stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel)),
                onBack = onBack,
            )
        )
        "search-pending", "search-retry", "search-empty" ->
            co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryView(
                state = co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryState.Empty(
                    onBack, IconButtonState(icon = R.drawable.ic_transaction_filters, onClick = {}),
                    onClear = {}, searchPending = screen == "search-pending",
                    searchRestricted = screen == "search-empty",
                    retryMemoSearch = if (screen == "search-retry") ({}) else null,
                ),
                search = TextFieldState(stringRes("invoice")) {},
                mainAppBarState = appBar,
            )
        "receipt-identifier", "receipt-retry" -> TransactionDetailView(
            state = TransactionDetailState(
                onBack = onBack, bookmarkButton = null,
                header = TransactionDetailHeaderState(
                    stringRes("Received"), stringRes("0.01"), listOf(imageRes(R.drawable.ic_transaction_received))
                ),
                info = if (screen == "receipt-retry") {
                    co.electriccoin.zcash.ui.screen.transactiondetail.info.ReceiveShieldedState(
                        memo = co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState(null, {}),
                        transactionId = stringRes("0123456789abcdef".repeat(4)), onTransactionIdClick = {},
                        completedTimestamp = stringRes("8 November 2026, 12:00"), note = null, isPending = false,
                    )
                } else ReceiveTransparentStateFixture.new().copy(
                    transactionId = stringRes("0123456789abcdef".repeat(4)), note = null,
                ),
                errorFooter = null,
                infoFooter = null, primaryButton = null, secondaryButton = null,
            ), mainAppBarState = appBar,
        )
        "wallet-receipt", "several-receipt", "memo-retry", "sprint-send", "receipt-missing" -> TransactionDetailView(
            state = TransactionDetailState(
                onBack = onBack, bookmarkButton = null,
                header = TransactionDetailHeaderState(stringRes("Sent"), stringRes("0.01"), listOf(imageRes(R.drawable.ic_transaction_received))),
                info = SendShieldStateFixture.new().let { receipt ->
                    receipt.copy(
                        address = "u1" + "abcdefghij".repeat(14),
                        recipientKind = when (screen) {
                            "wallet-receipt" -> co.electriccoin.zcash.ui.common.repository.RecipientKind.WALLET_ADDRESS
                            "several-receipt" -> co.electriccoin.zcash.ui.common.repository.RecipientKind.MULTIPLE
                            else -> receipt.recipientKind
                        },
                        completedTimestamp = stringRes("8 November 2026, 12:00"),
                        memo = if (screen == "memo-retry") {
                            co.electriccoin.zcash.ui.screen.transactiondetail.info.TransactionDetailMemosState(null, {})
                        } else receipt.memo,
                    )
                },
                errorFooter = null, infoFooter = null,
                receiptRefresh = if (screen == "receipt-missing") ReceiptRefresh(
                    stringRes(R.string.private_receipt_missing),
                    ButtonState(stringRes(R.string.private_receipt_refresh), onClick = {}),
                ) else null,
                primaryButton = if (screen == "receipt-missing") {
                    ButtonState(stringRes(R.string.transactionHistory_saveAddress), onClick = {})
                } else null,
                secondaryButton = if (screen == "receipt-missing") {
                    ButtonState(stringRes(R.string.annotation_addArticle), onClick = {})
                } else null,
                explorerLinks = listOf(TransactionExplorerLink(stringRes("Zcash transaction"), "ab".repeat(32), {})),
            ), mainAppBarState = appBar,
        )
        else -> return false
    }
    return true
}
