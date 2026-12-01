package co.electriccoin.zcash.ui.screen.accountlist

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.backFrom
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.isForegroundAtEntry
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyNavigator
import co.electriccoin.zcash.ui.design.component.AlertDialogState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsArgs
import co.electriccoin.zcash.ui.screen.editaccount.EditAccountArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.IOException
import co.electriccoin.zcash.ui.R as UiR
import co.electriccoin.zcash.ui.design.R as DesignR

class AccountListVM(
    private val getWalletAccounts: GetWalletAccountsUseCase,
    private val selectWalletAccount: SelectWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val viewOnlyNavigator: ViewOnlyNavigator,
    private val viewOnlyContent: ViewOnlyContent,
    private val observeAccountIcon: ObserveAccountIconUseCase,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    /**
     * One row callback per account, kept across emissions so an unchanged row's state stays equal
     * and the row skips recomposition on every balance update. A callback carries only the account's
     * UUID and resolves the account itself when it runs. Each emission drops the callbacks of
     * accounts that are gone. Touched on the main thread only.
     */
    private val onAccountClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private val onOptionsClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private var selectionJob: Job? = null
    private val mutableSelectionError = MutableStateFlow<AlertDialogState?>(null)
    val selectionError = mutableSelectionError.asStateFlow()
    private val openAddAccount: () -> Unit = {
        openOtherAction { canOpen ->
            viewModelScope.launch { viewOnlyNavigator.forwardToAddAccount(sourceEntryId, canOpen) }
        }
    }

    val state: StateFlow<AccountListState> =
        combine(getWalletAccounts.observe(), observeAccountIcon.observeAll(), ::createState)
            .stateIn(
                viewModel = this,
                initialValue = createState(null, emptyMap()),
                started = SharingStarted.WhileSubscribed(
                    stopTimeoutMillis = ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds,
                    replayExpirationMillis = 0,
                ),
            )

    private fun createState(
        accounts: List<WalletAccount>?,
        colors: Map<AccountUuid, Color>,
    ): AccountListState {
        accounts?.let(::forgetRemovedAccounts)
        return AccountListState.create(
            entries = accounts?.map { toEntry(it, observeAccountIcon.iconOf(colors, it)) },
            viewOnlySection = viewOnlyContent.accountListSection,
            viewOnlySectionPlural = viewOnlyContent.accountListSectionPlural,
            viewOnlyLabel = viewOnlyContent.topBarSubtitle,
            addAccountText = viewOnlyContent.addAccountButton,
            addAccountIcon = viewOnlyContent.addAccountButtonIcon,
            onAddAccountClick = openAddAccount,
            onBack = ::onBack,
        )
    }

    private fun forgetRemovedAccounts(accounts: List<WalletAccount>) {
        val current = accounts.mapTo(HashSet()) { it.sdkAccount.accountUuid }
        onAccountClicks.keys.retainAll(current)
        onOptionsClicks.keys.retainAll(current)
    }

    private fun toEntry(
        account: WalletAccount,
        icon: ImageResource,
    ) =
        AccountListEntry(
            kind =
                when (account) {
                    is ZodlAccount -> AccountListKind.ZODL
                    is KeystoneAccount -> AccountListKind.KEYSTONE
                    is LedgerAccount -> AccountListKind.LEDGER
                    is ViewOnlyAccount -> AccountListKind.VIEW_ONLY
                },
            icon = icon,
            name = account.name,
            balance = account.totalBalance,
            isSelected = account.isSelected,
            onClick =
                account.sdkAccount.accountUuid.let { uuid ->
                    onAccountClicks.getOrPut(uuid) { { selectAccount(uuid) } }
                },
            onOptionsClick = if (account is ZodlAccount) null else {
                val uuid = account.sdkAccount.accountUuid
                onOptionsClicks.getOrPut(uuid) { { openOptions(uuid) } }
            },
        )

    private fun openOptions(uuid: AccountUuid) {
        val buildRoute = {
            when (getWalletAccounts.observe().value?.firstOrNull { it.sdkAccount.accountUuid == uuid }) {
                is ViewOnlyAccount -> EditAccountArgs(accountKeyId = uuid.toStorageKeyId())
                is KeystoneAccount, is LedgerAccount -> WalletOptionsArgs(accountKeyId = uuid.toStorageKeyId())
                is ZodlAccount, null -> null
            }
        }
        if (buildRoute() == null) return
        openOtherAction { canOpen ->
            viewModelScope.launch {
                navigationRouter.commitFrom(sourceEntryId, canOpen) {
                    buildRoute()?.let { NavigationCommand.Forward(listOf(it)) }
                }
            }
        }
    }

    /**
     * Selects the account and closes the screen. The account is looked up when the row is tapped,
     * so the selection always uses its current state.
     */
    private fun selectAccount(accountUuid: AccountUuid) {
        if (selectionJob?.isActive == true || !navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        mutableSelectionError.value = null
        val account = getWalletAccounts.observe().value
            ?.firstOrNull { it.sdkAccount.accountUuid == accountUuid } ?: return
        selectionJob = viewModelScope.launch {
            val selection = currentCoroutineContext().job
            val accountStillAvailable = {
                getWalletAccounts.observe().value?.any { it.sdkAccount.accountUuid == accountUuid } == true
            }
            val ownsResult = { navigationRouter.isAtActivation(origin) && accountStillAvailable() }
            try {
                if (selectWalletAccount.selectIfAllowed(account) {
                        selection.isActive && accountStillAvailable() &&
                            navigationRouter.isAtActivation(origin, continuousForeground = true)
                    }
                ) {
                    navigationRouter.stageResultFrom(sourceEntryId, ownsResult) { NavigationCommand.Back }
                }
            } catch (_: IOException) {
                if (selection.isActive && ownsResult()) showSelectionError(accountUuid)
            }
        }
    }

    private fun showSelectionError(accountUuid: AccountUuid) {
        val dismiss = { mutableSelectionError.value = null }
        mutableSelectionError.value = AlertDialogState(
            title = stringRes(UiR.string.account_list_selection_error_title),
            text = stringRes(UiR.string.account_list_selection_error_message),
            confirmButtonState = ButtonState(
                text = stringRes(UiR.string.account_list_selection_retry),
                onClick = { selectAccount(accountUuid) },
            ),
            dismissButtonState = ButtonState(text = stringRes(DesignR.string.general_cancel), onClick = dismiss),
            onDismissRequest = dismiss,
        )
    }

    private fun openOtherAction(action: (() -> Boolean) -> Unit) {
        if (!navigationRouter.isForegroundAtEntry(sourceEntryId)) return
        val origin = sourceEntryId?.let { navigationRouter.activeEntry.value }
        cancelSelection()
        action { navigationRouter.isAtActivation(origin, continuousForeground = true) }
    }

    private fun onBack() {
        cancelSelection()
        navigationRouter.backFrom(sourceEntryId)
    }

    private fun cancelSelection() {
        selectionJob?.cancel()
        mutableSelectionError.value = null
        navigationRouter.discardResultFrom(sourceEntryId)
    }

}
