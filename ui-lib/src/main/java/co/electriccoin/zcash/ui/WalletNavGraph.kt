package co.electriccoin.zcash.ui

import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.composable
import androidx.navigation.compose.navigation
import androidx.navigation.navArgument
import androidx.navigation.toRoute
import co.electriccoin.zcash.ui.common.ledger.LedgerNavContributor
import co.electriccoin.zcash.ui.common.migration.MigrationNavContributor
import co.electriccoin.zcash.ui.common.viewmodel.WalletViewModel
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyNavContributor
import co.electriccoin.zcash.ui.common.voting.VotingNavContributor
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectABSwapRecipientUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectFiatCurrencyUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSelectSwapBlockchainUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSlippageUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToSwapAssetPickerUseCase
import co.electriccoin.zcash.ui.screen.about.AboutArgs
import co.electriccoin.zcash.ui.screen.about.AboutScreen
import co.electriccoin.zcash.ui.screen.accountlist.AccountListArgs
import co.electriccoin.zcash.ui.screen.accountlist.AccountListScreen
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsArgs
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsScreen
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookArgs
import co.electriccoin.zcash.ui.screen.addressbook.AddressBookScreen
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientArgs
import co.electriccoin.zcash.ui.screen.addressbook.SelectABRecipientScreen
import co.electriccoin.zcash.ui.screen.advancedsettings.AdvancedSettingsArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.AdvancedSettingsScreen
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.DebugArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.DebugScreen
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.db.DebugDBArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.db.DebugDBScreen
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.orchardbalance.DebugOrchardBalanceArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.orchardbalance.DebugOrchardBalanceScreen
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.text.DebugTextArgs
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.text.DebugTextScreen
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownArgs
import co.electriccoin.zcash.ui.screen.balances.breakdown.BalanceBreakdownScreen
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceArgs
import co.electriccoin.zcash.ui.screen.balances.spendable.SpendableBalanceScreen
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletArgs
import co.electriccoin.zcash.ui.screen.choosehwwallet.ChooseHWWalletScreen
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerArgs
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerScreen
import co.electriccoin.zcash.ui.screen.colorpicker.ColorPickerArgs
import co.electriccoin.zcash.ui.screen.colorpicker.ColorPickerScreen
import co.electriccoin.zcash.ui.screen.connectkeystone.connect.ConnectKeystoneArgs
import co.electriccoin.zcash.ui.screen.connectkeystone.connect.ConnectKeystoneScreen
import co.electriccoin.zcash.ui.screen.connectkeystone.connected.KeystoneConnectedArgs
import co.electriccoin.zcash.ui.screen.connectkeystone.connected.KeystoneConnectedScreen
import co.electriccoin.zcash.ui.screen.connectkeystone.explainer.KeystoneExplainerScreen
import co.electriccoin.zcash.ui.screen.connectkeystone.explainer.KeystoneExplainerScreenArgs
import co.electriccoin.zcash.ui.screen.contact.AddGenericABContactArgs
import co.electriccoin.zcash.ui.screen.contact.AddGenericABContactScreen
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactArgs
import co.electriccoin.zcash.ui.screen.contact.AddZashiABContactScreen
import co.electriccoin.zcash.ui.screen.contact.UpdateGenericABContactArgs
import co.electriccoin.zcash.ui.screen.contact.UpdateABContactByIdentityArgs
import co.electriccoin.zcash.ui.screen.contact.UpdateGenericABContactScreen
import co.electriccoin.zcash.ui.screen.crashreporting.AndroidCrashReportingOptIn
import co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiArgs
import co.electriccoin.zcash.ui.screen.error.SeedRecoveryResetArgs
import co.electriccoin.zcash.ui.screen.deletewallet.ResetZashiScreen
import co.electriccoin.zcash.ui.screen.disconnect.DisconnectArgs
import co.electriccoin.zcash.ui.screen.disconnect.DisconnectScreen
import co.electriccoin.zcash.ui.screen.editaccount.EditAccountArgs
import co.electriccoin.zcash.ui.screen.editaccount.EditAccountScreen
import co.electriccoin.zcash.ui.screen.error.AndroidErrorBottomSheet
import co.electriccoin.zcash.ui.screen.error.AndroidErrorDialog
import co.electriccoin.zcash.ui.screen.error.ErrorBottomSheet
import co.electriccoin.zcash.ui.screen.error.ErrorDialog
import co.electriccoin.zcash.ui.screen.error.SyncErrorArgs
import co.electriccoin.zcash.ui.screen.error.SyncErrorScreen
import co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInArgs
import co.electriccoin.zcash.ui.screen.exchangerate.optin.ExchangeRateOptInScreen
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerArgs
import co.electriccoin.zcash.ui.screen.exchangerate.picker.CurrencyConversionPickerScreen
import co.electriccoin.zcash.ui.screen.exchangerate.settings.ExchangeRateSettingsArgs
import co.electriccoin.zcash.ui.screen.exchangerate.settings.ExchangeRateSettingsScreen
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableArgs
import co.electriccoin.zcash.ui.screen.exchangerateunavailable.ExchangeRateUnavailableScreen
import co.electriccoin.zcash.ui.screen.exportdata.WrapExportPrivateData
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKScreen
import co.electriccoin.zcash.ui.screen.exportvk.confirm.ExportVKConfirmArgs
import co.electriccoin.zcash.ui.screen.exportvk.confirm.ExportVKConfirmScreen
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailArgs
import co.electriccoin.zcash.ui.screen.exportvk.detail.VKDetailScreen
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoArgs
import co.electriccoin.zcash.ui.screen.heightinfo.HeightInfoScreen
import co.electriccoin.zcash.ui.screen.home.AndroidHome
import co.electriccoin.zcash.ui.screen.home.HomeArgs
import co.electriccoin.zcash.ui.screen.home.backup.AndroidWalletBackupDetail
import co.electriccoin.zcash.ui.screen.home.backup.AndroidWalletBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.SeedBackupInfo
import co.electriccoin.zcash.ui.screen.home.backup.WalletBackupDetail
import co.electriccoin.zcash.ui.screen.home.disconnected.AndroidWalletDisconnectedInfo
import co.electriccoin.zcash.ui.screen.home.disconnected.WalletDisconnectedInfo
import co.electriccoin.zcash.ui.screen.home.reporting.AndroidCrashReportOptIn
import co.electriccoin.zcash.ui.screen.home.reporting.CrashReportOptIn
import co.electriccoin.zcash.ui.screen.home.restoring.AndroidWalletRestoringInfo
import co.electriccoin.zcash.ui.screen.home.restoring.WalletRestoringInfo
import co.electriccoin.zcash.ui.screen.home.resyncing.AndroidWalletResyncingInfo
import co.electriccoin.zcash.ui.screen.home.resyncing.WalletResyncingInfo
import co.electriccoin.zcash.ui.screen.home.shieldfunds.AndroidShieldFundsInfo
import co.electriccoin.zcash.ui.screen.home.shieldfunds.ShieldFundsInfo
import co.electriccoin.zcash.ui.screen.home.syncing.AndroidWalletSyncingInfo
import co.electriccoin.zcash.ui.screen.home.syncing.WalletSyncingInfo
import co.electriccoin.zcash.ui.screen.home.updating.AndroidWalletUpdatingInfo
import co.electriccoin.zcash.ui.screen.home.updating.WalletUpdatingInfo
import co.electriccoin.zcash.ui.screen.hotfix.enhancement.EnhancementHotfixArgs
import co.electriccoin.zcash.ui.screen.hotfix.enhancement.EnhancementHotfixScreen
import co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixArgs
import co.electriccoin.zcash.ui.screen.hotfix.ephemeral.EphemeralHotfixScreen
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsArgs
import co.electriccoin.zcash.ui.screen.insufficientfunds.InsufficientFundsScreen
import co.electriccoin.zcash.ui.screen.integrations.IntegrationsArgs
import co.electriccoin.zcash.ui.screen.integrations.IntegrationsScreen
import co.electriccoin.zcash.ui.screen.ironwood.IronwoodAnnouncementArgs
import co.electriccoin.zcash.ui.screen.ironwood.IronwoodAnnouncementScreen
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenArgs
import co.electriccoin.zcash.ui.screen.keepopen.KeepOpenScreen
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import co.electriccoin.zcash.ui.screen.more.MoreScreen
import co.electriccoin.zcash.ui.screen.pay.PayArgs
import co.electriccoin.zcash.ui.screen.pay.PayScreen
import co.electriccoin.zcash.ui.screen.pay.info.PayInfoArgs
import co.electriccoin.zcash.ui.screen.pay.info.PayInfoScreen
import co.electriccoin.zcash.ui.screen.qrcode.QrCodeScreen
import co.electriccoin.zcash.ui.screen.receive.ReceiveAddressType
import co.electriccoin.zcash.ui.screen.receive.ReceiveArgs
import co.electriccoin.zcash.ui.screen.receive.ReceiveScreen
import co.electriccoin.zcash.ui.screen.receive.info.ShieldedAddressInfoArgs
import co.electriccoin.zcash.ui.screen.receive.info.ShieldedAddressInfoScreen
import co.electriccoin.zcash.ui.screen.receive.info.TransparentAddressInfoArgs
import co.electriccoin.zcash.ui.screen.receive.info.TransparentAddressInfoScreen
import co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftArgs
import co.electriccoin.zcash.ui.screen.redeemgift.RedeemGiftScreen
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardArgs
import co.electriccoin.zcash.ui.screen.redeemgift.ScanGiftCardScreen
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkArgs
import co.electriccoin.zcash.ui.screen.redeemgift.paste.PasteGiftCardLinkScreen
import co.electriccoin.zcash.ui.screen.request.RequestArgs
import co.electriccoin.zcash.ui.screen.request.RequestScreen
import co.electriccoin.zcash.ui.screen.restore.info.AndroidSeedInfo
import co.electriccoin.zcash.ui.screen.restore.info.SeedInfo
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmArgs
import co.electriccoin.zcash.ui.screen.resync.confirm.ResyncConfirmScreen
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateArgs
import co.electriccoin.zcash.ui.screen.resync.date.ResyncDateScreen
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationArgs
import co.electriccoin.zcash.ui.screen.resync.estimation.ResyncEstimationScreen
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightArgs
import co.electriccoin.zcash.ui.screen.resync.height.ResyncHeightScreen
import co.electriccoin.zcash.ui.screen.reviewtransaction.AndroidReviewTransaction
import co.electriccoin.zcash.ui.screen.reviewtransaction.ReviewTransactionArgs
import co.electriccoin.zcash.ui.screen.scan.ScanArgs
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressScreen
import co.electriccoin.zcash.ui.screen.scan.ScanZashiAddressScreen
import co.electriccoin.zcash.ui.screen.scan.thirdparty.AndroidThirdPartyScan
import co.electriccoin.zcash.ui.screen.scan.thirdparty.ThirdPartyScan
import co.electriccoin.zcash.ui.screen.scankeystone.ScanKeystonePCZTRequest
import co.electriccoin.zcash.ui.screen.scankeystone.WrapScanKeystonePCZTRequest
import co.electriccoin.zcash.ui.screen.send.Send
import co.electriccoin.zcash.ui.screen.send.WrapSend
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionScreen
import co.electriccoin.zcash.ui.screen.swap.SwapArgs
import co.electriccoin.zcash.ui.screen.swap.SwapScreen
import co.electriccoin.zcash.ui.screen.swap.ab.AddSwapABContactArgs
import co.electriccoin.zcash.ui.screen.swap.ab.AddSwapABContactScreen
import co.electriccoin.zcash.ui.screen.swap.ab.SelectABSwapRecipientArgs
import co.electriccoin.zcash.ui.screen.swap.ab.SelectSwapABRecipientScreen
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailArgs
import co.electriccoin.zcash.ui.screen.swap.detail.SwapDetailScreen
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportArgs
import co.electriccoin.zcash.ui.screen.swap.detail.support.SwapSupportScreen
import co.electriccoin.zcash.ui.screen.swap.info.DepositSwapInfoArgs
import co.electriccoin.zcash.ui.screen.swap.info.DepositSwapInfoScreen
import co.electriccoin.zcash.ui.screen.swap.info.SwapInfoArgs
import co.electriccoin.zcash.ui.screen.swap.info.SwapInfoScreen
import co.electriccoin.zcash.ui.screen.swap.info.SwapRefundAddressInfoArgs
import co.electriccoin.zcash.ui.screen.swap.info.SwapRefundAddressInfoScreen
import co.electriccoin.zcash.ui.screen.swap.lock.EphemeralLockArgs
import co.electriccoin.zcash.ui.screen.swap.lock.EphemeralLockScreen
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchArgs
import co.electriccoin.zcash.ui.screen.swap.mismatch.SwapQuoteMismatchScreen
import co.electriccoin.zcash.ui.screen.swap.orconfirmation.ORSwapConfirmationArgs
import co.electriccoin.zcash.ui.screen.swap.orconfirmation.ORSwapConfirmationScreen
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapAssetPickerScreen
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerArgs
import co.electriccoin.zcash.ui.screen.swap.picker.SwapBlockchainPickerScreen
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteArgs
import co.electriccoin.zcash.ui.screen.swap.quote.SwapQuoteScreen
import co.electriccoin.zcash.ui.screen.swap.refundwarning.SwapRefundWarningArgs
import co.electriccoin.zcash.ui.screen.swap.refundwarning.SwapRefundWarningScreen
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageArgs
import co.electriccoin.zcash.ui.screen.swap.slippage.SwapSlippageScreen
import co.electriccoin.zcash.ui.screen.taxexport.AndroidTaxExport
import co.electriccoin.zcash.ui.screen.taxexport.TaxExport
import co.electriccoin.zcash.ui.screen.texunsupported.AndroidTEXUnsupported
import co.electriccoin.zcash.ui.screen.texunsupported.TEXUnsupportedArgs
import co.electriccoin.zcash.ui.screen.theme.darklook.ThemeDarkLookArgs
import co.electriccoin.zcash.ui.screen.theme.darklook.ThemeDarkLookScreen
import co.electriccoin.zcash.ui.screen.theme.settings.ThemeSettingsArgs
import co.electriccoin.zcash.ui.screen.theme.settings.ThemeSettingsScreen
import co.electriccoin.zcash.ui.screen.tor.optin.TorOptInArgs
import co.electriccoin.zcash.ui.screen.tor.optin.TorOptInScreen
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsScreen
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailArgs
import co.electriccoin.zcash.ui.screen.transactiondetail.TransactionDetailScreen
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFiltersArgs
import co.electriccoin.zcash.ui.screen.transactionfilters.TransactionFiltersScreen
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryArgs
import co.electriccoin.zcash.ui.screen.transactionhistory.ActivityHistoryScreen
import co.electriccoin.zcash.ui.screen.transactionnote.AndroidTransactionNote
import co.electriccoin.zcash.ui.screen.transactionnote.TransactionNote
import co.electriccoin.zcash.ui.screen.transactionprogress.BoundTransactionProgressArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressArgs
import co.electriccoin.zcash.ui.screen.transactionprogress.TransactionProgressScreen
import co.electriccoin.zcash.ui.screen.walletbackup.AndroidWalletBackup
import co.electriccoin.zcash.ui.screen.walletbackup.WalletBackup
import co.electriccoin.zcash.ui.screen.warning.WrapNotEnoughSpace
import co.electriccoin.zcash.ui.screen.warning.viewmodel.StorageCheckViewModel
import org.koin.compose.koinInject

fun NavGraphBuilder.walletNavGraph(
    storageCheckViewModel: StorageCheckViewModel,
    walletViewModel: WalletViewModel,
    navigationRouter: NavigationRouter,
) {
    navigation<MainAppGraph>(startDestination = HomeArgs) {
        composable<HomeArgs> {
            AndroidHome(it.id)

            val showIronwoodAnnouncement by
                walletViewModel.shouldShowIronwoodAnnouncement.collectAsStateWithLifecycle()
            LaunchedEffect(showIronwoodAnnouncement) {
                if (showIronwoodAnnouncement) {
                    navigationRouter.forward(IronwoodAnnouncementArgs)
                }
            }

            val isEnoughSpace by storageCheckViewModel.isEnoughSpace.collectAsStateWithLifecycle()
            if (isEnoughSpace == false) {
                navigationRouter.forward(NavigationTargets.NOT_ENOUGH_SPACE)
            }
        }
        composable<IronwoodAnnouncementArgs> { IronwoodAnnouncementScreen() }
        composable<MoreArgs> { MoreScreen() }
        composable<AdvancedSettingsArgs> { AdvancedSettingsScreen(it.id) }
        composable<ChooseServerArgs> { ChooseServerScreen(it.id) }
        composable<WalletBackup> { AndroidWalletBackup(it.toRoute(), it.id) }
        composable<ResetZashiArgs> { ResetZashiScreen(it.id) }
        composable<SeedRecoveryResetArgs> { ResetZashiScreen(it.id, it.toRoute()) }
        composable<AboutArgs> { AboutScreen() }
        composable<co.electriccoin.zcash.ui.screen.donation.DonationArgs> {
            co.electriccoin.zcash.ui.screen.donation.DonationScreen(it.toRoute(), it.id)
        }
        dialogComposable<IntegrationsArgs> { IntegrationsScreen() }
        composable<ExchangeRateSettingsArgs> { ExchangeRateSettingsScreen(it.id) }
        composable(NavigationTargets.CRASH_REPORTING_OPT_IN) { AndroidCrashReportingOptIn() }
        composable<ScanKeystonePCZTRequest> { WrapScanKeystonePCZTRequest(it.toRoute(), it.id) }
        composable<SignKeystoneTransactionArgs> { SignKeystoneTransactionScreen(it.id) }
        composable<AccountListArgs> { AccountListScreen(it.id) }
        dialogComposable<WalletOptionsArgs> { WalletOptionsScreen(it.toRoute(), it.id) }
        composable<EditAccountArgs> { EditAccountScreen(it.toRoute(), it.id) }
        composable<ScanArgs> { ScanZashiAddressScreen(it.toRoute(), it.id) }
        composable(NavigationTargets.EXPORT_PRIVATE_DATA) { WrapExportPrivateData(it.id) }
        composable<ExportVKArgs> { ExportVKScreen(it.id) }
        dialogComposable<ExportVKConfirmArgs> { ExportVKConfirmScreen(it.toRoute(), it.id) }
        composable<VKDetailArgs> { VKDetailScreen(it.toRoute(), it.id) }
        composable(NavigationTargets.NOT_ENOUGH_SPACE) {
            WrapNotEnoughSpace(
                goPrevious = { navigationRouter.back() },
                goSettings = { navigationRouter.forward(MoreArgs) }
            )
        }
        composable<AddressBookArgs> { AddressBookScreen(it.id) }
        composable<SelectABRecipientArgs> { SelectABRecipientScreen(it.toRoute(), it.id) }
        composable<AddZashiABContactArgs> { AddZashiABContactScreen(it.toRoute(), it.id) }
        composable(
            route = "${NavigationTargets.QR_CODE}/{${NavigationArgs.ADDRESS_TYPE}}",
            arguments = listOf(navArgument(NavigationArgs.ADDRESS_TYPE) { type = NavType.Companion.IntType })
        ) { backStackEntry ->
            val addressType =
                backStackEntry.arguments?.getInt(NavigationArgs.ADDRESS_TYPE) ?: ReceiveAddressType.Unified.ordinal
            QrCodeScreen(addressType, backStackEntry.id)
        }
        composable<RequestArgs> { RequestScreen(it.toRoute(), it.id) }
        composable<ConnectKeystoneArgs> { ConnectKeystoneScreen() }
        composable<ChooseHWWalletArgs> { ChooseHWWalletScreen(it.id) }
        dialogComposable<KeystoneExplainerScreenArgs> { KeystoneExplainerScreen() }
        hardwareEnrollmentScreens()
        composable<KeystoneConnectedArgs> { KeystoneConnectedScreen() }
        composable<KeepOpenArgs> { KeepOpenScreen(it.toRoute()) }
        dialogComposable<HeightInfoArgs> { HeightInfoScreen() }
        composable<ReviewTransactionArgs> { AndroidReviewTransaction(it.toRoute(), it.id) }
        composable<TransactionProgressArgs> { TransactionProgressScreen(BoundTransactionProgressArgs(null), it.id) }
        composable<BoundTransactionProgressArgs> { TransactionProgressScreen(it.toRoute(), it.id) }
        composable<ActivityHistoryArgs> { ActivityHistoryScreen() }
        dialogComposable<TransactionFiltersArgs> { TransactionFiltersScreen() }
        composable<TransactionDetailArgs> { TransactionDetailScreen(it.toRoute(), it.id) }
        dialogComposable<TransactionNote> { AndroidTransactionNote(it.toRoute(), it.id) }
        composable<TaxExport> { AndroidTaxExport(it.id) }
        composable<ReceiveArgs> { ReceiveScreen(it.id) }
        composable<Send> { WrapSend(it.toRoute(), it.id) }
        dialogComposable<TEXUnsupportedArgs> { AndroidTEXUnsupported(it.toRoute()) }
        dialogComposable<InsufficientFundsArgs> { InsufficientFundsScreen() }
        dialogComposable<SeedInfo> { AndroidSeedInfo(it.id) }
        composable<WalletBackupDetail> { AndroidWalletBackupDetail(it.toRoute(), it.id) }
        dialogComposable<SeedBackupInfo> { AndroidWalletBackupInfo(it.id) }
        dialogComposable<ShieldFundsInfo> { AndroidShieldFundsInfo(it.id) }
        dialogComposable<WalletDisconnectedInfo> { AndroidWalletDisconnectedInfo() }
        dialogComposable<WalletRestoringInfo> { AndroidWalletRestoringInfo() }
        dialogComposable<WalletSyncingInfo> { AndroidWalletSyncingInfo() }
        dialogComposable<WalletResyncingInfo> { AndroidWalletResyncingInfo() }
        dialogComposable<WalletUpdatingInfo> { AndroidWalletUpdatingInfo() }
        dialogComposable<ErrorDialog> { AndroidErrorDialog(it.toRoute(), it.id) }
        dialogComposable<ErrorBottomSheet> { AndroidErrorBottomSheet(it.toRoute(), it.id) }
        dialogComposable<ExchangeRateUnavailableArgs> { ExchangeRateUnavailableScreen(it.id) }
        dialogComposable<SyncErrorArgs> { SyncErrorScreen(it.toRoute(), it.id) }
        dialogComposable<SpendableBalanceArgs> { SpendableBalanceScreen(it.id) }
        dialogComposable<BalanceBreakdownArgs> { BalanceBreakdownScreen(it.id) }
        composable<CrashReportOptIn> { AndroidCrashReportOptIn() }
        composable<ThirdPartyScan> { AndroidThirdPartyScan(it.id, walletRoutesAllowed = true) }
        composable<ScanGiftCardArgs> { ScanGiftCardScreen(it.toRoute(), it.id) }
        composable<PasteGiftCardLinkArgs> { PasteGiftCardLinkScreen(it.id) }
        composable<RedeemGiftArgs> { RedeemGiftScreen(it.toRoute(), it.id) }
        dialogComposable<SwapAssetPickerArgs> {
            val args = it.toRoute<SwapAssetPickerArgs>()
            koinInject<NavigateToSwapAssetPickerUseCase>().requests.Content(args.requestId, it.id) {
                SwapAssetPickerScreen(args)
            }
        }
        dialogComposable<SwapBlockchainPickerArgs> {
            val args = it.toRoute<SwapBlockchainPickerArgs>()
            koinInject<NavigateToSelectSwapBlockchainUseCase>().requests.Content(args.requestId, it.id) {
                SwapBlockchainPickerScreen(args)
            }
        }
        dialogComposable<CurrencyConversionPickerArgs> {
            val args = it.toRoute<CurrencyConversionPickerArgs>()
            koinInject<NavigateToSelectFiatCurrencyUseCase>().requests.Content(args.requestId, it.id) {
                CurrencyConversionPickerScreen(args)
            }
        }
        composable<SwapArgs> { SwapScreen(it.id) }
        dialogComposable<SwapSlippageArgs> {
            val args = it.toRoute<SwapSlippageArgs>()
            koinInject<NavigateToSlippageUseCase>().requests.Content(args.requestId, it.id) {
                SwapSlippageScreen(args)
            }
        }
        dialogComposable<ColorPickerArgs> { ColorPickerScreen(it.toRoute(), it.id) }
        dialogComposable<SwapRefundWarningArgs> { SwapRefundWarningScreen(it.toRoute()) }
        dialogComposable<SwapInfoArgs> { SwapInfoScreen() }
        dialogComposable<DepositSwapInfoArgs> { DepositSwapInfoScreen() }
        dialogComposable<SwapQuoteArgs> { SwapQuoteScreen(it.id) }
        composable<ScanGenericAddressArgs> { ScanGenericAddressScreen(it.toRoute(), it.id) }
        composable<SelectABSwapRecipientArgs> {
            val args = it.toRoute<SelectABSwapRecipientArgs>()
            koinInject<NavigateToSelectABSwapRecipientUseCase>().requests.Content(args.requestId, it.id) {
                SelectSwapABRecipientScreen(args, it.id)
            }
        }
        composable<AddSwapABContactArgs> { AddSwapABContactScreen(it.toRoute(), it.id) }
        composable<AddGenericABContactArgs> { AddGenericABContactScreen(it.toRoute(), it.id) }
        composable<UpdateGenericABContactArgs> {
            UpdateGenericABContactScreen(it.toRoute<UpdateGenericABContactArgs>(), it.id)
        }
        composable<UpdateABContactByIdentityArgs> {
            UpdateGenericABContactScreen(it.toRoute<UpdateABContactByIdentityArgs>(), it.id)
        }
        composable<TorSettingsArgs> { TorSettingsScreen(it.id) }
        composable<ThemeSettingsArgs> { ThemeSettingsScreen(it.id) }
        dialogComposable<ThemeDarkLookArgs> { ThemeDarkLookScreen(it.toRoute(), it.id) }
        composable<TorOptInArgs> { TorOptInScreen(it.id) }
        dialogComposable<ShieldedAddressInfoArgs> { ShieldedAddressInfoScreen() }
        dialogComposable<TransparentAddressInfoArgs> { TransparentAddressInfoScreen() }
        composable<ExchangeRateOptInArgs> { ExchangeRateOptInScreen(it.id) }
        composable<PayArgs> { PayScreen(it.id) }
        dialogComposable<PayInfoArgs> { PayInfoScreen() }
        composable<ORSwapConfirmationArgs> { ORSwapConfirmationScreen(it.id) }
        composable<SwapDetailArgs> { SwapDetailScreen(it.toRoute(), it.id) }
        dialogComposable<SwapRefundAddressInfoArgs> { SwapRefundAddressInfoScreen(it.toRoute()) }
        dialogComposable<SwapSupportArgs> { SwapSupportScreen(it.toRoute(), it.id) }
        dialogComposable<SwapQuoteMismatchArgs> { SwapQuoteMismatchScreen(it.toRoute(), it.id) }
        dialogComposable<EphemeralHotfixArgs> { EphemeralHotfixScreen(it.toRoute(), it.id) }
        dialogComposable<EnhancementHotfixArgs> { EnhancementHotfixScreen() }
        dialogComposable<EphemeralLockArgs> { EphemeralLockScreen() }
        composable<DebugArgs> { DebugScreen() }
        composable<DebugDBArgs> { DebugDBScreen() }
        composable<DebugOrchardBalanceArgs> { DebugOrchardBalanceScreen() }
        dialogComposable<DebugTextArgs> { DebugTextScreen(it.toRoute()) }
        composable<ResyncConfirmArgs> { ResyncConfirmScreen() }
        composable<ResyncDateArgs> { ResyncDateScreen(it.toRoute(), it.id) }
        composable<ResyncEstimationArgs> { ResyncEstimationScreen(it.toRoute()) }
        composable<ResyncHeightArgs> { ResyncHeightScreen() }
        composable<DisconnectArgs> { DisconnectScreen(it.toRoute(), it.id) }
        // Migration destinations are contributed by the feature-migration module — see
        // MigrationNavContributor in MigrationContracts.kt (wired via Koin in the app module).
        org.koin.mp.KoinPlatform.getKoin().getAll<MigrationNavContributor>().forEach {
            it.contribute(this)
        }
        // Voting destinations are contributed by the feature-voting module — see
        // VotingNavContributor in VotingContracts.kt (wired via Koin in the app module).
        org.koin.mp.KoinPlatform.getKoin().getAll<VotingNavContributor>().forEach {
            it.contribute(this)
        }
        org.koin.mp.KoinPlatform.getKoin().getAll<LedgerNavContributor>().forEach {
            it.contribute(this)
        }
        org.koin.mp.KoinPlatform.getKoin().getAll<ViewOnlyNavContributor>().forEach {
            it.contribute(this)
        }
    }
}
