package co.electriccoin.zcash.ui.screen.keepopen

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.provider.KeepScreenOnSyncSessionProvider
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyNavigator
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.component.ZashiDisclaimerState
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.common.KeepOpenState
import co.electriccoin.zcash.ui.screen.connectkeystone.connected.KeystoneConnectedArgs
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class KeepOpenVM(
    application: Application,
    private val flow: KeepOpenFlow,
    private val keepScreenOnSyncSessionProvider: KeepScreenOnSyncSessionProvider,
    private val navigationRouter: NavigationRouter,
    private val ledgerNavigator: LedgerNavigator,
    private val viewOnlyNavigator: ViewOnlyNavigator,
    private val viewOnlyContent: ViewOnlyContent,
) : AndroidViewModel(application) {
    private var savedChoice: Boolean? = null
    private var visit: ScreenVisit? = null
    private val current = MutableStateFlow(createState(true))
    val state = current.asStateFlow()

    internal fun onVisit(resumed: ScreenVisit?) {
        visit = resumed
    }

    private fun createState(isChecked: Boolean) =
        when (flow) {
            KeepOpenFlow.RESTORE -> {
                KeepOpenState(
                    description = stringRes(R.string.smartBanner_help_restore_info),
                    subtitle = stringRes(R.string.keepZodlOpenSubtitleRestore),
                    disclaimer = getDisclaimer(R.string.keep_open_restore_warning),
                    checkboxLabel = stringRes(R.string.keepScreenOnRestoring),
                    isChecked = isChecked,
                    onCheckedChange = ::onChecked,
                    button =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.restoreInfo_gotIt),
                            onClick = ::onButtonClick,
                        ),
                )
            }

            KeepOpenFlow.RESYNC -> {
                KeepOpenState(
                    description = stringRes(R.string.keepZodlOpenInstructionsResyncing),
                    subtitle = stringRes(R.string.keepZodlOpenSubtitleResync),
                    disclaimer = getDisclaimer(R.string.keep_open_resync_warning),
                    checkboxLabel = stringRes(R.string.keepScreenOnResyncing),
                    isChecked = isChecked,
                    onCheckedChange = ::onChecked,
                    button =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                            onClick = ::onButtonClick,
                        ),
                )
            }

            KeepOpenFlow.KEYSTONE,
            KeepOpenFlow.LEDGER -> {
                KeepOpenState(
                    description = stringRes(R.string.keepZodlOpenInstructionsHWWallet),
                    subtitle = stringRes(R.string.keepZodlOpenSubtitleHWWallet),
                    disclaimer =
                        getDisclaimer(
                            if (flow == KeepOpenFlow.LEDGER) {
                                R.string.keep_open_hw_wallet_warning
                            } else {
                                R.string.keep_open_keystone_warning
                            }
                        ),
                    checkboxLabel = stringRes(R.string.keepScreenOnSyncing),
                    isChecked = isChecked,
                    onCheckedChange = ::onChecked,
                    button =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                            onClick = ::onButtonClick,
                        ),
                    buttonTestTag = KeepOpenTag.OK_BTN,
                )
            }

            KeepOpenFlow.VIEW_ONLY -> {
                KeepOpenState(
                    description = viewOnlyContent.keepOpenDescription,
                    subtitle = viewOnlyContent.keepOpenSubtitle,
                    disclaimer = ZashiDisclaimerState.warning(viewOnlyContent.keepOpenDisclaimer),
                    checkboxLabel = viewOnlyContent.keepOpenCheckboxLabel,
                    isChecked = isChecked,
                    onCheckedChange = ::onChecked,
                    button =
                        ButtonState(
                            text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_ok),
                            onClick = ::onButtonClick,
                        ),
                    buttonTestTag = KeepOpenTag.OK_BTN,
                )
            }
        }

    private fun getDisclaimer(value: Int) =
        ZashiDisclaimerState.warning(stringRes(value))

    private fun onChecked(checked: Boolean) {
        val screen = current.value
        if (screen.button.isEnabled) current.value = screen.copy(isChecked = checked)
    }

    private fun onButtonClick() {
        val origin = visit
        val screen = current.value
        if (origin == null || !origin.isCurrent() || !screen.button.isEnabled) return
        // A save completed while paused may already have outlived its sync session.
        if (savedChoice == screen.isChecked) return continueAfterSave()
        current.value = screen.copy(button = screen.button.copy(isEnabled = false, isLoading = true))
        viewModelScope.launch {
            try {
                keepScreenOnSyncSessionProvider.saveChoice(
                    enabled = screen.isChecked,
                    forImport = flow != KeepOpenFlow.RESTORE && flow != KeepOpenFlow.RESYNC
                )
            } catch (_: IOException) {
                current.value = screen.copy(button = screen.button.copy(text = stringRes(R.string.keep_open_retry)))
                return@launch
            }
            savedChoice = screen.isChecked
            current.value = createState(screen.isChecked)
            if (origin.isCurrent() && visit === origin) continueAfterSave()
        }
    }

    private fun continueAfterSave() {
        when (flow) {
            KeepOpenFlow.RESTORE, KeepOpenFlow.RESYNC -> navigationRouter.backToRoot()
            KeepOpenFlow.KEYSTONE -> navigationRouter.forward(KeystoneConnectedArgs)
            KeepOpenFlow.LEDGER -> ledgerNavigator.forwardToConnected()
            KeepOpenFlow.VIEW_ONLY -> viewOnlyNavigator.forwardToImported()
        }
    }
}
