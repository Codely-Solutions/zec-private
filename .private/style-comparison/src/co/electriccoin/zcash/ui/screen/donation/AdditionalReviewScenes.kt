package co.electriccoin.zcash.ui.screen.donation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.screen.theme.settings.*
import co.electriccoin.zcash.ui.screen.theme.darklook.*
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.component.destructive
import co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiState
import co.electriccoin.zcash.ui.screen.deletewallet.resetBackupWarning
import co.electriccoin.zcash.ui.common.appbar.ZashiMainTopAppBarState
import co.electriccoin.zcash.ui.design.component.*
import co.electriccoin.zcash.ui.design.component.listitem.ListItemState
import co.electriccoin.zcash.ui.design.util.*
import co.electriccoin.zcash.ui.screen.receive.*
import co.electriccoin.zcash.ui.screen.advancedsettings.*
import co.electriccoin.zcash.ui.screen.walletbackup.*
import co.electriccoin.zcash.ui.screen.transactiondetail.*
import co.electriccoin.zcash.ui.screen.swap.quote.*

/** Synthetic display-only state. Every payment, clipboard and destructive action is inert. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun AdditionalReviewScene(screen: String, onBack: () -> Unit, appBar: ZashiMainTopAppBarState): Boolean {
    var selectedMode by remember(screen) {
        mutableStateOf(when (screen) {
            "theme-settings-light" -> AppearanceMode.LIGHT
            "theme-settings-dark" -> AppearanceMode.DARK
            else -> AppearanceMode.SYSTEM
        })
    }
    var shortLock by remember(screen) { mutableStateOf(false) }
    var selectedOled by remember(screen) { mutableStateOf(screen == "dark-look-oled") }
    when (screen) {
        "reset-keep", "reset-delete", "reset-confirm" -> {
            val keep = screen == "reset-keep"
            co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiView(
                ResetZashiState(
                    onBack = onBack,
                    checkboxState = CheckboxState(
                        title = stringRes(R.string.deleteWallet_metadataWarn1),
                        subtitle = stringRes(
                            if (keep) R.string.deleteWallet_metadataRestore else R.string.deleteWallet_metadataWarn2
                        ),
                        isChecked = keep, onClick = {},
                    ),
                    buttonState = ButtonState(stringRes(R.string.general_confirm), onClick = {}),
                    confirmationDialog = if (screen == "reset-confirm") {
                        ZashiConfirmationState.destructive(
                            title = stringRes(R.string.deleteWallet_review_title),
                            message = resetBackupWarning(keep),
                            primaryText = stringRes(R.string.deleteWallet_actionButtonTitle),
                            onPrimary = {}, onBack = onBack,
                        )
                    } else null,
                )
            )
        }
        "tx-refresh", "tx-invalid" -> co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixView(
            co.electriccoin.zcash.ui.screen.hotfix.enhancement.transactionRefreshState(
                if (screen == "tx-invalid") "abcd" else "ab".repeat(32),
                false, null, {}, {}, onBack,
            )
        )
        "wallet-menu" -> {
            val app = androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application
            val menu = remember(app) {
                co.electriccoin.zcash.ui.screen.more.MoreVM(
                    co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider(app),
                    co.electriccoin.zcash.ui.NavigationRouterImpl(),
                ).state.value
            }
            co.electriccoin.zcash.ui.screen.more.MoreView(menu.copy(onBack = onBack))
        }
        "server-badged" -> co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerView(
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
                saveButton = ButtonState(stringRes("Save"), onClick = {}),
                dialogState = null, onBack = onBack,
            )
        )
        "about", "about-update", "about-update-error" -> co.electriccoin.zcash.ui.screen.about.view.About(
            onBack = onBack,
            configInfo = co.electriccoin.zcash.ui.fixture.ConfigInfoFixture.new(),
            versionInfo = co.electriccoin.zcash.ui.fixture.VersionInfoFixture.new(),
            onPrivacyPolicy = {},
            onTermsOfUse = {},
            updates = {
                co.electriccoin.zcash.ui.screen.updates.AppUpdateContent(
                    checking = false,
                    currentAsOf = if (screen == "about") {
                        java.time.Instant.parse("2026-12-01T12:30:00Z").toEpochMilli()
                    } else null,
                    failed = screen == "about-update-error",
                    availableTag = if (screen == "about-update") "1.2.3" else null,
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
        "receive" -> ReceiveView(
            state = ReceiveState(
                items = listOf(true, false).map { shielded ->
                    ReceiveAddressState(
                        icon = imageRes(R.drawable.ic_zec_round_full), title = stringRes("ZEC Private"),
                        subtitle = styledStringResource(if (shielded) "Shielded address" else "Transparent address"),
                        isExpanded = true,
                        colorMode = if (shielded) ReceiveAddressState.ColorMode.ZASHI else ReceiveAddressState.ColorMode.DEFAULT,
                        infoIconButton = IconButtonState(R.drawable.ic_receive_zashi_shielded_info, onClick = {}),
                        onClick = {}, isShielded = shielded, onCopyClicked = {}, onQrClicked = {}, onRequestClicked = {},
                    )
                }, isLoading = false, onBack = onBack,
            ), appBarState = appBar,
        )
        "csv-history", "csv-incomplete" -> co.electriccoin.zcash.ui.screen.taxexport.TaxExportView(
            co.electriccoin.zcash.ui.screen.taxexport.TaxExportState(
                text = stringRes(R.string.taxExport_desc, stringRes(R.string.accounts_zashi)),
                exportButton = ButtonState(stringRes(R.string.taxExport_download), onClick = {}),
                error = if (screen == "csv-incomplete") stringRes(R.string.taxExport_incomplete) else null,
                partialButton = if (screen == "csv-incomplete") ButtonState(
                    text = stringRes(R.string.taxExport_partial),
                    style = co.electriccoin.zcash.ui.design.component.ButtonStyle.SECONDARY,
                    onClick = {},
                ) else null,
                onBack = onBack,
            )
        )
        "wallet-database" -> co.electriccoin.zcash.ui.screen.exportdata.view.ExportPrivateData(
            snackbarHostState = remember { androidx.compose.material3.SnackbarHostState() },
            onBack = onBack, onAgree = {}, onConfirm = {},
        )
        "settings" -> AdvancedSettings(
            AdvancedSettingsState(
                onBack = onBack,
                items = listOf(
                    ListItemState(title = stringRes(R.string.settings_recoveryPhrase), bigIcon = imageRes(R.drawable.ic_advanced_settings_recovery), onClick = {}),
                    ListItemState(title = stringRes(R.string.settings_exportPrivateData), bigIcon = imageRes(R.drawable.ic_advanced_settings_export), onClick = {}),
                    ListItemState(title = stringRes(R.string.exportViewingKey_settingsItem), bigIcon = imageRes(R.drawable.ic_advanced_settings_viewing_key), onClick = {}),
                    ListItemState(title = stringRes(R.string.taxExport_taxFile), bigIcon = imageRes(R.drawable.ic_advanced_settings_tax), onClick = {}),
                    ListItemState(
                        title = stringRes(R.string.settings_chooseServer),
                        subtitle = stringRes(R.string.choose_server_relay),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_choose_server), onClick = {},
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_private), subtitle = stringRes(R.string.settings_tor_off),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_privacy), onClick = {},
                    ),
                ),
                deleteButton = ButtonState(stringRes(R.string.settings_deleteZashi), onClick = {}),
            ),
            shortLock = shortLock,
            onShortLock = { shortLock = it },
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
        "swap-review", "swap-unverified", "crosspay-review", "price-warning", "price-unavailable", "price-checking" -> SwapQuoteView(
            SwapQuoteState.Success(
                title = stringRes(if (screen == "crosspay-review") "Pay now" else "Swap"), rotateIcon = screen == "swap-review",
                publicDeposit = screen == "crosspay-review",
                from = SwapTokenAmountState(
                    amount = stringRes("0.01"), fiatAmount = stringRes("$0.40"),
                    chain = stringRes("Zcash"), token = stringRes("ZEC"),
                    bigIcon = imageRes(R.drawable.ic_zec_round_full), smallIcon = if (screen == "swap-unverified") null else imageRes(
                    if (screen == "crosspay-review") co.electriccoin.zcash.ui.design.R.drawable.ic_zec_unshielded
                    else co.electriccoin.zcash.ui.design.R.drawable.ic_zec_shielded
                )),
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
                    "price-warning" -> PriceCheckNoticeState(
                        stringRes(R.string.private_price_poor, "24.8"),
                        stringRes(R.string.private_price_check_details), true,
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
