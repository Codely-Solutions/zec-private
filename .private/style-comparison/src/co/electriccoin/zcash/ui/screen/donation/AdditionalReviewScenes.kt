package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import cash.z.ecc.android.sdk.fixture.WalletAddressFixture
import co.electriccoin.zcash.receive.ReceiveAction
import co.electriccoin.zcash.receive.ReceiveAddresses
import co.electriccoin.zcash.receive.ReceiveReceiver
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.screen.theme.settings.*
import co.electriccoin.zcash.ui.screen.theme.darklook.*
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.common.model.IndependentPriceCheck
import co.electriccoin.zcash.ui.design.component.*
import co.electriccoin.zcash.ui.design.component.listitem.ListItemState
import co.electriccoin.zcash.ui.design.util.*
import co.electriccoin.zcash.ui.screen.receive.*
import co.electriccoin.zcash.ui.screen.qrcode.QrCodeState
import co.electriccoin.zcash.ui.screen.qrcode.QrCodeView
import co.electriccoin.zcash.ui.screen.advancedsettings.*
import co.electriccoin.zcash.ui.screen.walletbackup.*
import co.electriccoin.zcash.ui.screen.transactiondetail.*
import co.electriccoin.zcash.ui.screen.swap.quote.*
import java.math.BigDecimal
import kotlinx.coroutines.runBlocking

/** Synthetic display-only state. Every payment, clipboard and destructive action is inert. */
@Composable
internal fun AdditionalReviewScene(screen: String, onBack: () -> Unit, appBar: ZashiMainTopAppBarState): Boolean {
    var selectedMode by remember(screen) {
        mutableStateOf(when (screen) {
            "theme-settings-light" -> AppearanceMode.LIGHT
            "theme-settings-dark" -> AppearanceMode.DARK
            else -> AppearanceMode.SYSTEM
        })
    }
    var selectedOled by remember(screen) { mutableStateOf(screen == "dark-look-oled") }
    when (screen) {
        "server-badged", "server-save-error" -> co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerView(
            co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerState(
                connectionMode = co.electriccoin.zcash.ui.screen.chooseserver.ServerConnectionModeState(
                    automatic = RadioButtonState(stringRes("Automatic"), false, onClick = {}),
                    manual = RadioButtonState(stringRes("Manual"), true, onClick = {}),
                    automaticBadge = stringRes("Recommended"),
                ),
                fastest = co.electriccoin.zcash.ui.screen.chooseserver.ServerListState.Fastest(
                    title = stringRes("Fastest servers"),
                    servers = listOf(co.electriccoin.zcash.ui.screen.chooseserver.ServerState.Default(
                        key = "synthetic-active", radioButtonState = RadioButtonState(
                            stringRes("Example server"), true, onClick = {},
                        ), badge = stringRes("Active"),
                    )),
                    retryButton = ButtonState(stringRes("Retry"), onClick = {}), isLoading = false,
                ),
                other = co.electriccoin.zcash.ui.screen.chooseserver.ServerListState.Other(
                    title = stringRes("Other servers"), servers = emptyList(),
                ),
                saveButton = ButtonState(stringRes(R.string.serverSetup_save), onClick = {}),
                dialogState = if (screen == "server-save-error") {
                    co.electriccoin.zcash.ui.screen.chooseserver.ServerDialogState.SaveFailure(
                        AlertDialogState(
                            title = stringRes(R.string.choose_server_save_error_title),
                            text = stringRes(R.string.choose_server_save_error_text),
                            confirmButtonState = ButtonState(
                                stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok), onClick = {},
                            ),
                        )
                    )
                } else null,
                onBack = onBack,
            )
        )
        "swap-support-loading", "swap-support-ready" -> {
            co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportView(
                co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportState(
                    title = stringRes(R.string.reportSwap_title),
                    message = stringRes(R.string.reportSwap_msg),
                    reportIssueButton = ButtonState(
                        text = stringRes(R.string.reportSwap_report),
                        isEnabled = screen == "swap-support-ready",
                        onClick = {},
                    ),
                    shareQuoteButton = if (screen == "swap-support-ready") {
                        ButtonState(
                            text = stringRes(R.string.reportSwap_shareQuote),
                            style = co.electriccoin.zcash.ui.design.component.ButtonStyle.SECONDARY,
                            onClick = {},
                        )
                    } else null,
                    onBack = {},
                )
            )
        }
        "about", "about-update", "about-update-error" -> co.electriccoin.zcash.ui.screen.about.view.About(
            onBack = onBack,
            configInfo = co.electriccoin.zcash.ui.fixture.ConfigInfoFixture.new(),
            versionInfo = co.electriccoin.zcash.ui.fixture.VersionInfoFixture.new(),
            onPrivacyPolicy = {},
            onTermsOfUse = {},
            updates = {
                co.electriccoin.zcash.ui.screen.updates.AppUpdateContent(
                    checking = false, current = screen == "about",
                    failed = screen == "about-update-error",
                    availableTag = if (screen == "about-update") "v3.19.0-private.17" else null,
                    onCheck = {}, onOpenRelease = {}, onObtainium = {},
                )
            },
        )
        "selection-indicators" -> BlankSurface {
            androidx.compose.foundation.layout.Column {
                listOf(true, false).forEach { enabled ->
                    listOf(false, true).forEach { checked ->
                        androidx.compose.material3.Text("Enabled: $enabled, selected: $checked")
                        ZashiCheckboxIndicator(isChecked = checked, isEnabled = enabled)
                        ZashiRadioButton(
                            RadioButtonState(
                                text = stringRes("Selection"), isChecked = checked,
                                isEnabled = enabled, onClick = {},
                            )
                        )
                        ZashiSelectionIndicator(
                            isChecked = checked, isEnabled = enabled, circular = true, useDot = true,
                        )
                    }
                }
            }
        }
        "theme-settings", "theme-settings-system", "theme-settings-light", "theme-settings-dark" -> ThemeSettingsView(
            ThemeSettingsState(
                options = listOf(AppearanceMode.SYSTEM, AppearanceMode.LIGHT, AppearanceMode.DARK).map { mode ->
                    AppearanceModeOptionState(mode, selectedMode == mode, onClick = { selectedMode = mode })
                },
                saveButton = ButtonState(stringRes(R.string.currencyConversion_saveBtn), onClick = {}),
                onBack = onBack,
            )
        )
        "dark-look", "dark-look-classic", "dark-look-oled" -> ThemeDarkLookView(
            ThemeDarkLookState(
                options = listOf(false, true).map { oled ->
                    DarkLookOptionState(oled, selectedOled == oled, onClick = { selectedOled = oled })
                },
                saveButton = ButtonState(stringRes(R.string.currencyConversion_saveBtn), onClick = {}),
                onBack = onBack,
            )
        )
        "receive" -> {
            var selected by remember { mutableStateOf(ReceiveReceiver.SHIELDED) }
            ReceiveView(
                state = ReceiveState.Ready(
                addresses = ReceiveAddresses("synthetic-shielded-address", "synthetic-transparent-address", selected),
                icon = imageRes(R.drawable.ic_zec_round_full),
                shieldedTitle = stringRes(R.string.accounts_zashi_shieldedAddress),
                transparentTitle = stringRes(R.string.accounts_zashi_transparentAddress),
                isSoftwareAccount = true, onAction = { row, action ->
                    if (action == ReceiveAction.EXPAND) selected = row.receiver
                }, onBack = onBack,
                ), appBarState = appBar,
            )
        }
        "receive-qr" -> QrCodeView(
            state = QrCodeState.Prepared(
                title = stringRes(R.string.accounts_zashi_shieldedAddress),
                walletAddress = remember { runBlocking { WalletAddressFixture.unified() } },
                onAddressCopy = {}, onQrCodeShare = {}, onBack = onBack,
            ),
            snackbarHostState = remember { SnackbarHostState() },
        )
        "settings" -> AdvancedSettings(
            AdvancedSettingsState(
                onBack = onBack,
                items = listOf(
                    ListItemState(title = stringRes(R.string.settings_recoveryPhrase), bigIcon = imageRes(R.drawable.ic_advanced_settings_recovery), onClick = {}),
                    ListItemState(title = stringRes(R.string.settings_exportPrivateData), bigIcon = imageRes(R.drawable.ic_advanced_settings_export), onClick = {}),
                    ListItemState(title = stringRes(R.string.settings_chooseServer), bigIcon = imageRes(R.drawable.ic_advanced_settings_choose_server), onClick = {}),
                    ListItemState(title = stringRes(R.string.currencyConversion_title), bigIcon = imageRes(R.drawable.ic_advanced_settings_currency_conversion), onClick = {}),
                ),
                deleteButton = ButtonState(stringRes(R.string.settings_deleteZashi), onClick = {}),
            )
        )
        "recovery" -> WalletBackupView(
            WalletBackupState(
                seed = SeedTextState((1..24).joinToString(" ") { "sample$it" }, isRevealed = true),
                birthday = SeedSecretState(stringRes(R.string.recoveryPhraseDisplay_birthdayTitle), stringRes("4600000"), true, null, null),
                info = IconButtonState(R.drawable.ic_help, onClick = {}),
                primaryButton = ButtonState(stringRes("Done"), onClick = onBack),
                secondaryButton = null, onBack = onBack,
                copyPhrase = ButtonState(stringRes(R.string.recovery_copy_phrase), onClick = {}),
                copyBirthday = ButtonState(stringRes(R.string.recovery_copy_birthday), onClick = {}),
            )
        )
        "activity-details" -> TransactionDetailView(
            state = TransactionDetailState(
                onBack = onBack, bookmarkButton = IconButtonState(R.drawable.ic_transaction_detail_no_bookmark, onClick = {}),
                header = TransactionDetailHeaderState(stringRes("Received"), stringRes("0.01"), listOf(imageRes(R.drawable.ic_transaction_received))),
                info = ReceiveShieldedStateFixture.new().copy(completedTimestamp = stringRes("8 November 2026, 12:00")), errorFooter = null, infoFooter = null,
                primaryButton = null, secondaryButton = null,
                explorerLinks = listOf(TransactionExplorerLink(
                    label = stringRes("Zcash transaction"), transactionId = "ab".repeat(32), onOpen = {},
                )),
            ), mainAppBarState = appBar,
        )
        "swap-review", "crosspay-review", "price-warning", "price-unavailable", "price-checking" -> SwapQuoteView(
            SwapQuoteState.Success(
                title = stringRes(if (screen == "crosspay-review") "Pay now" else "Swap"), rotateIcon = screen == "swap-review",
                from = SwapTokenAmountState(amount = stringRes("0.01"), fiatAmount = stringRes("$0.40"), chain = stringRes("Zcash"), token = stringRes("ZEC"), bigIcon = imageRes(R.drawable.ic_zec_round_full), smallIcon = imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded)),
                to = SwapTokenAmountState(amount = stringRes("0.000004"), fiatAmount = stringRes("$0.39"), chain = stringRes("Bitcoin"), token = stringRes("BTC"), bigIcon = imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc), smallIcon = imageRes(co.electriccoin.zcash.ui.design.R.drawable.ic_token_btc),
                    valueDifference = QuoteValueDifferenceState(
                        percentage = stringRes("-3.47%"),
                        explanation = stringRes(if (screen == "crosspay-review") R.string.private_value_difference_buffered else R.string.private_value_difference_known),
                        isNegative = true,
                    )),
                items = listOf(
                    SwapQuoteInfoItem(stringRes("Pay from"), styledStringResource("ZEC Private")),
                    SwapQuoteInfoItem(stringRes("Pay to"), styledStringResource("Synthetic destination")),
                    SwapQuoteInfoItem(stringRes(R.string.private_wallet_transaction_fee), styledStringResource("0.0001 ZEC")),
                ),
                amount = SwapQuoteInfoItem(stringRes("Total amount"), styledStringResource("0.0101 ZEC")),
                primaryButton = ButtonState(
                    stringRes(if (screen == "price-warning") "Swap anyway" else "Confirm"),
                    isEnabled = screen != "price-checking", onClick = {},
                ),
                priceCheck = when (screen) {
                    "price-warning" -> mapPriceCheck(
                        IndependentPriceCheck.Compared(BigDecimal("-24.8"), Long.MAX_VALUE, listOf("Kraken")),
                    )
                    "price-unavailable" -> PriceCheckNoticeState(
                        stringRes(R.string.private_price_unavailable),
                        stringRes(R.string.private_price_unavailable_details),
                        showInline = false,
                    )
                    "price-checking" -> PriceCheckNoticeState(
                        stringRes(R.string.private_price_checking),
                        stringRes(R.string.private_price_check_details),
                    )
                    else -> null
                },
                infoText = stringRes("Synthetic review only. No payment can be submitted."), onBack = onBack,
            )
        )
        else -> return SwapSprintScene(screen, onBack, appBar)
    }
    return true
}
