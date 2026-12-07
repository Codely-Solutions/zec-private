package co.electriccoin.zcash.ui.screen.accountlist

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import cash.z.ecc.sdk.ANDROID_STATE_FLOW_TIMEOUT
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.commitFrom
import co.electriccoin.zcash.ui.discardResultFrom
import co.electriccoin.zcash.ui.isAtActivation
import co.electriccoin.zcash.ui.retainsVisit
import co.electriccoin.zcash.ui.stageResultFrom
import co.electriccoin.zcash.ui.walletScreenActionChanges
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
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
    private val appAccess: AppAccessSession,
    private val walletAccess: WalletWriteAccess,
    private val sourceEntryId: String? = null,
) : ViewModel() {
    override fun onCleared() {
        navigationRouter.discardResultFrom(sourceEntryId)
        super.onCleared()
    }
    /**
     * Keep stable row callbacks across balance updates within one unlocked foreground visit.
     * A callback resolves the current account by UUID when it runs. A new visit gets new callbacks.
     */
    private var renderedOwner: ActionOwner? = null
    private val onAccountClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private val onOptionsClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private var selectionJob: Job? = null
    private val selectionFailure = MutableStateFlow<SelectionFailure?>(null)
    private val currentOwner: ActionOwner
        get() = ActionOwner(
            visit = sourceEntryId?.let { id -> navigationRouter.activeEntry.value?.takeIf { it.id == id } },
            grant = appAccess.grant.value,
            generation = walletAccess.token(),
        )

    private val ownership = merge(navigationRouter.walletScreenActionChanges(sourceEntryId, appAccess),
        walletAccess.admissionChanges).map { currentOwner }.distinctUntilChanged()

    val selectionError: StateFlow<AlertDialogState?> = combine(selectionFailure, ownership) { failure, owner ->
        failure?.takeIf { it.owner.permits(continuousForeground = false) && owner.permits() }
            ?.let { renderSelectionError(it, owner) }
    }.stateIn(viewModel = this, initialValue = null, started = SharingStarted.Eagerly)

    val state: StateFlow<AccountListState> =
        combine(getWalletAccounts.observe(), observeAccountIcon.observeAll(), ownership, ::createState)
            .stateIn(
                viewModel = this,
                initialValue = createState(null, emptyMap(), currentOwner),
                started = SharingStarted.WhileSubscribed(
                    stopTimeoutMillis = ANDROID_STATE_FLOW_TIMEOUT.inWholeMilliseconds,
                    replayExpirationMillis = 0,
                ),
            )

    private fun createState(
        accounts: List<WalletAccount>?,
        colors: Map<AccountUuid, Color>,
        owner: ActionOwner,
    ): AccountListState {
        if (renderedOwner != owner) {
            onAccountClicks.clear()
            onOptionsClicks.clear()
            renderedOwner = owner
        }
        accounts?.let { current ->
            val ids = current.mapTo(HashSet()) { it.sdkAccount.accountUuid }
            onAccountClicks.keys.retainAll(ids)
            onOptionsClicks.keys.retainAll(ids)
        }
        return AccountListState.create(
            entries = accounts?.map { toEntry(it, observeAccountIcon.iconOf(colors, it), owner) },
            viewOnlySection = viewOnlyContent.accountListSection,
            viewOnlySectionPlural = viewOnlyContent.accountListSectionPlural,
            viewOnlyLabel = viewOnlyContent.topBarSubtitle,
            addAccountText = viewOnlyContent.addAccountButton,
            addAccountIcon = viewOnlyContent.addAccountButtonIcon,
            onAddAccountClick = {
                openOtherAction(owner) { canOpen ->
                    viewModelScope.launch { viewOnlyNavigator.forwardToAddAccount(sourceEntryId, canOpen) }
                }
            },
            onBack = { onBack(owner) },
        )
    }


    private fun toEntry(
        account: WalletAccount,
        icon: ImageResource,
        owner: ActionOwner,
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
                    onAccountClicks.getOrPut(uuid) { { selectAccount(uuid, owner) } }
                },
            onOptionsClick = if (account is ZodlAccount) null else {
                val uuid = account.sdkAccount.accountUuid
                onOptionsClicks.getOrPut(uuid) { { openOptions(uuid, owner) } }
            },
        )

    private fun openOptions(uuid: AccountUuid, owner: ActionOwner) {
        val buildRoute = {
            when (getWalletAccounts.observe().value?.firstOrNull { it.sdkAccount.accountUuid == uuid }) {
                is ViewOnlyAccount -> EditAccountArgs(accountKeyId = uuid.toStorageKeyId())
                is KeystoneAccount, is LedgerAccount -> WalletOptionsArgs(accountKeyId = uuid.toStorageKeyId())
                is ZodlAccount, null -> null
            }
        }
        if (buildRoute() == null) return
        openOtherAction(owner) { canOpen ->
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
    private fun selectAccount(accountUuid: AccountUuid, owner: ActionOwner) {
        if (selectionJob?.isActive == true || !owner.permits()) return
        selectionFailure.value = null
        val account = getWalletAccounts.observe().value
            ?.firstOrNull { it.sdkAccount.accountUuid == accountUuid } ?: return
        selectionJob = viewModelScope.launch {
            val selection = currentCoroutineContext().job
            val accountStillAvailable = {
                getWalletAccounts.observe().value?.any { it.sdkAccount.accountUuid == accountUuid } == true
            }
            val ownsResult = { owner.permits(continuousForeground = false) && accountStillAvailable() }
            try {
                val saved = walletAccess.write(owner.generation) {
                    selectWalletAccount.selectIfAllowed(account) {
                        selection.isActive && owner.permits() && accountStillAvailable()
                    }
                }
                if (saved == true) {
                    navigationRouter.stageResultFrom(sourceEntryId, ownsResult) { NavigationCommand.Back }
                }
            } catch (_: IOException) {
                if (selection.isActive && ownsResult()) {
                    selectionFailure.value = SelectionFailure(accountUuid, owner)
                }
            }
        }
    }

    private fun renderSelectionError(failure: SelectionFailure, owner: ActionOwner): AlertDialogState {
        val stillCurrent = { owner.permits() && selectionFailure.value === failure }
        val dismiss = { if (stillCurrent()) selectionFailure.value = null }
        return AlertDialogState(
            title = stringRes(UiR.string.account_list_selection_error_title),
            text = stringRes(UiR.string.account_list_selection_error_message),
            confirmButtonState = ButtonState(
                text = stringRes(UiR.string.account_list_selection_retry),
                onClick = { if (stillCurrent()) selectAccount(failure.accountUuid, owner) },
            ),
            dismissButtonState = ButtonState(text = stringRes(DesignR.string.general_cancel), onClick = dismiss),
            onDismissRequest = dismiss,
        )
    }

    private fun openOtherAction(owner: ActionOwner, action: (() -> Boolean) -> Unit) {
        if (!owner.permits()) return
        cancelSelection()
        action { owner.permits() }
    }

    private fun onBack(owner: ActionOwner) {
        if (!owner.permits()) return
        cancelSelection()
        viewModelScope.launch {
            navigationRouter.commitFrom(sourceEntryId, { owner.permits() }) { NavigationCommand.Back }
        }
    }

    private fun ActionOwner.permits(continuousForeground: Boolean = true): Boolean {
        val ownsVisit = if (visit == null) {
            sourceEntryId == null
        } else if (continuousForeground) {
            navigationRouter.isAtActivation(visit, continuousForeground = true)
        } else {
            navigationRouter.retainsVisit(visit)
        }
        return ownsVisit && appAccess.permits(grant) && walletAccess.permits(generation)
    }

    private class SelectionFailure(val accountUuid: AccountUuid, val owner: ActionOwner)

    private data class ActionOwner(
        val visit: ActiveNavigationEntry?,
        val grant: AppAccessSession.Grant?,
        val generation: Long,
    )

    private fun cancelSelection() {
        selectionJob?.cancel()
        selectionFailure.value = null
        navigationRouter.discardResultFrom(sourceEntryId)
    }

}
