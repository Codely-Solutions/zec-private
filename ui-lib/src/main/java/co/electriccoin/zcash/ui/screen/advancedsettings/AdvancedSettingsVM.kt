package co.electriccoin.zcash.ui.screen.advancedsettings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import cash.z.ecc.sdk.model.WalletRelay
import co.electriccoin.zcash.ui.BuildConfig
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.NavigationTargets
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.migration.MigrationGate
import co.electriccoin.zcash.ui.common.migration.MigrationNavigator
import co.electriccoin.zcash.ui.common.model.DistributionDimension
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.WalletRestoringState
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.usecase.GetSelectedEndpointUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.GetWalletRestoringStateUseCase
import co.electriccoin.zcash.ui.common.usecase.IsServerAutomaticUseCase
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToResetWalletUseCase
import co.electriccoin.zcash.ui.common.usecase.NavigateToWalletBackupUseCase
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.listitem.ListItemState
import co.electriccoin.zcash.ui.design.util.StringResource
import co.electriccoin.zcash.ui.design.util.imageRes
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.advancedsettings.debug.DebugArgs
import co.electriccoin.zcash.ui.screen.chooseserver.ChooseServerArgs
import co.electriccoin.zcash.ui.screen.exportvk.ExportVKArgs
import co.electriccoin.zcash.ui.screen.taxexport.TaxExport
import co.electriccoin.zcash.ui.screen.tor.settings.TorSettingsArgs
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.WhileSubscribed
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Suppress("TooManyFunctions")
class AdvancedSettingsVM(
    getWalletRestoringState: GetWalletRestoringStateUseCase,
    getWalletAccounts: GetWalletAccountsUseCase,
    private val navigationRouter: NavigationRouter,
    private val navigateToWalletBackup: NavigateToWalletBackupUseCase,
    private val getVersionInfo: GetVersionInfoProvider,
    private val navigateToResetWallet: NavigateToResetWalletUseCase,
    private val migrationGate: MigrationGate,
    private val migrationNavigator: MigrationNavigator,
    getSelectedEndpoint: GetSelectedEndpointUseCase,
    isServerAutomatic: IsServerAutomaticUseCase,
    isTorEnabled: IsTorEnabledUseCase,
) : ViewModel() {
    private val versionInfo by lazy { getVersionInfo() }

    private val restartAvailable = MutableStateFlow(false)

    init {
        viewModelScope.launch { restartAvailable.value = migrationGate.isRestartAvailable() }
    }

    private val serverMode = combine(getSelectedEndpoint.observe(), isServerAutomatic.observe()) { endpoint, auto ->
        when {
            endpoint == null -> null
            WalletRelay.isRelay(endpoint) -> stringRes(R.string.choose_server_relay)
            auto -> stringRes(R.string.serverSetup_automatic)
            else -> stringRes(R.string.serverSetup_manual)
        }
    }

    private val torPreference = isTorEnabled.observePreference().map { enabled ->
        when (enabled) {
            true -> stringRes(R.string.settings_tor_on)
            false -> stringRes(R.string.settings_tor_off)
            null -> null
        }
    }

    val state: StateFlow<AdvancedSettingsState> =
        combine(
            getWalletRestoringState.observe(),
            getWalletAccounts.observe(),
            restartAvailable,
            serverMode.optionalSubtitle(),
            torPreference.optionalSubtitle(),
        ) { walletState, accounts, isRestartAvailable, server, tor ->
            createState(walletState, accounts, isRestartAvailable, server, tor)
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(ANDROID_STATE_FLOW_TIMEOUT),
            initialValue =
                createState(
                    getWalletRestoringState.observe().value,
                    getWalletAccounts.observe().value,
                    restartAvailable.value,
                )
        )

    /**
     * A selected account that cannot spend gets no Export Private Data entry. Export Viewing Key
     * stays: such an account carries the full viewing key it was imported from, and exporting it, or
     * the incoming viewing key derived from it, reveals nothing beyond what was imported.
     */
    private fun createState(
        walletRestoringState: WalletRestoringState,
        accounts: List<WalletAccount>?,
        isRestartAvailable: Boolean,
        server: StringResource? = null,
        tor: StringResource? = null,
    ): AdvancedSettingsState {
        val selectedAccount = accounts.orEmpty().firstOrNull { it.isSelected }
        val restoring = walletRestoringState == WalletRestoringState.RESTORING
        return AdvancedSettingsState(
            onBack = ::onBack,
            items =
                listOfNotNull(
                    ListItemState(
                        title = stringRes(R.string.settings_recoveryPhrase),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_recovery),
                        onClick = ::onSeedRecoveryClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_exportPrivateData),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_export),
                        onClick = ::onExportPrivateDataClick
                    ).takeIf { selectedAccount?.isSpendable == true },
                    ListItemState(
                        title = stringRes(R.string.exportViewingKey_settingsItem),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_viewing_key),
                        onClick = ::onExportVKClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.taxExport_taxFile),
                        bigIcon =
                            imageRes(
                                if (walletRestoringState == WalletRestoringState.RESTORING) {
                                    R.drawable.ic_advanced_settings_tax_disabled
                                } else {
                                    R.drawable.ic_advanced_settings_tax
                                }
                            ),
                        isEnabled = !restoring,
                        onClick = ::onTaxExportClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_chooseServer),
                        subtitle = server,
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_choose_server),
                        onClick = ::onChooseServerClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.settings_private),
                        subtitle = tor,
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_privacy),
                        onClick = ::onPrivacyClick
                    ),
                    ListItemState(
                        title = stringRes(R.string.advanced_settings_crash_reporting),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_crash_reporting),
                        onClick = ::onCrashReportingClick
                    ).takeIf { versionInfo.distribution == DistributionDimension.STORE },
                    ListItemState(
                        title = stringRes(co.electriccoin.zcash.ui.design.R.string.restartMigration_settingsItem),
                        bigIcon = imageRes(R.drawable.ic_advanced_settings_restart_migration),
                        onClick = ::onRestartMigrationClick,
                    ).takeIf { isRestartAvailable },
                    ListItemState(
                        title = stringRes("Debug menu"),
                        onClick = ::onDebugMenuClick
                    ).takeIf { BuildConfig.DEBUG },
                ),
            deleteButton =
                ButtonState(
                    text = stringRes(R.string.settings_deleteZashi),
                    onClick = ::onResetWalletClick,
                ),
        )
    }

    private fun onPrivacyClick() = navigationRouter.forward(TorSettingsArgs)

    fun onBack() = navigationRouter.back()

    private fun onChooseServerClick() = navigationRouter.forward(ChooseServerArgs)

    private fun onDebugMenuClick() = navigationRouter.forward(DebugArgs)

    private fun onCrashReportingClick() = navigationRouter.forward(NavigationTargets.CRASH_REPORTING_OPT_IN)

    private fun onTaxExportClick() = navigationRouter.forward(TaxExport)

    private fun onSeedRecoveryClick() =
        viewModelScope.launch {
            navigateToWalletBackup(isOpenedFromSeedBackupInfo = false)
        }

    private fun onExportPrivateDataClick() = navigationRouter.forward(NavigationTargets.EXPORT_PRIVATE_DATA)

    private fun onExportVKClick() = navigationRouter.forward(ExportVKArgs)

    private fun onResetWalletClick() = viewModelScope.launch { navigateToResetWallet() }

    private fun onRestartMigrationClick() = migrationNavigator.forwardToRestartMigration()

    // private fun onResyncWalletClick() = navigationRouter.forward(ResyncConfirmArgs)
}

// An unreadable preference must not prevent access to backup or recovery.
private fun Flow<StringResource?>.optionalSubtitle() = onStart { emit(null) }.catch { cause ->
    if (cause !is Exception || cause is kotlinx.coroutines.CancellationException) throw cause
    emit(null)
}
