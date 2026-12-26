package co.electriccoin.zcash.ui.screen.accountlist

import androidx.compose.ui.graphics.Color
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.ScreenVisit
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.model.ownedTotal
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.model.stateIn
import co.electriccoin.zcash.ui.common.model.toStorageKeyId
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.GetWalletAccountsUseCase
import co.electriccoin.zcash.ui.common.usecase.ObserveAccountIconUseCase
import co.electriccoin.zcash.ui.common.usecase.SelectWalletAccountUseCase
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyContent
import co.electriccoin.zcash.ui.common.viewonly.ViewOnlyNavigator
import co.electriccoin.zcash.ui.deliverFromVisit
import co.electriccoin.zcash.ui.design.component.AlertDialogState
import co.electriccoin.zcash.ui.design.component.ButtonState
import co.electriccoin.zcash.ui.design.util.ImageResource
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.navigateFromVisit
import co.electriccoin.zcash.ui.screen.accountlist.options.WalletOptionsArgs
import co.electriccoin.zcash.ui.screen.editaccount.EditAccountArgs
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import java.io.IOException

class AccountListVM(
    private val getWalletAccounts: GetWalletAccountsUseCase,
    private val selectWalletAccount: SelectWalletAccountUseCase,
    private val navigationRouter: NavigationRouter,
    private val viewOnlyNavigator: ViewOnlyNavigator,
    private val viewOnlyContent: ViewOnlyContent,
    private val observeAccountIcon: ObserveAccountIconUseCase,
    appAccess: AppAccessSession,
    walletAccess: WalletWriteAccess,
) : ViewModel() {
    /**
     * One row callback per account, kept across emissions so an unchanged row's state stays equal
     * and the row skips recomposition on every balance update. A callback carries only the account's
     * UUID and resolves the account itself when it runs. Each emission drops the callbacks of
     * accounts that are gone. Touched on the main thread only.
     */
    private val onAccountClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private val onOptionsClicks = mutableMapOf<AccountUuid, () -> Unit>()
    private var renderedOwner: WalletsActionOwner? = null
    private val visits = MutableStateFlow<WalletsVisit?>(null)
    private val owners = walletActionOwners(visits, appAccess, walletAccess)
    private val accounts = getWalletAccounts.observe()
    private var selectionJob: Job? = null
    private val selectionFailure = MutableStateFlow<SelectionFailure?>(null)
    private val savedSelection = MutableStateFlow<SavedSelection?>(null)

    init {
        viewModelScope.launch {
            combine(savedSelection, owners, ::Pair).collectLatest { (saved, owner) ->
                if (saved != null && owner != null) finishSelection(saved, owner)
            }
        }
    }

    internal fun onVisit(entryId: String, visit: ScreenVisit?) {
        visits.value = visit?.let { WalletsVisit(entryId, it) }
    }

    val state: StateFlow<AccountListState> =
        combine(accounts, observeAccountIcon.observeAll(), owners, ::createState)
            .stateIn(viewModel = this, initialValue = createState(null, emptyMap(), null))

    val selectionError: StateFlow<AlertDialogState?> =
        combine(selectionFailure, owners, accounts) { failure, owner, rows ->
            if (failure == null || owner == null) return@combine null
            val hasAccount = rows?.any { it.sdkAccount.accountUuid == failure.uuid } == true
            if (hasAccount && owner.permits() && failure.owner.retainsEntry(owner)) {
                renderSelectionError(failure, owner)
            } else {
                null
            }
        }.stateIn(this)

    private fun createState(
        accounts: List<WalletAccount>?,
        colors: Map<AccountUuid, Color>,
        owner: WalletsActionOwner?,
    ): AccountListState {
        if (renderedOwner != owner) {
            onAccountClicks.clear()
            onOptionsClicks.clear()
            renderedOwner = owner
        }
        accounts?.let(::forgetRemovedAccounts)
        return AccountListState.create(
            entries = accounts?.map { toEntry(it, observeAccountIcon.iconOf(colors, it), owner) },
            viewOnlySection = viewOnlyContent.accountListSection,
            viewOnlySectionPlural = viewOnlyContent.accountListSectionPlural,
            viewOnlyLabel = viewOnlyContent.topBarSubtitle,
            addAccountText = viewOnlyContent.addAccountButton,
            addAccountIcon = viewOnlyContent.addAccountButtonIcon,
            onAddAccountClick = {
                owner?.let { routeFrom(it) { NavigationCommand.Forward(listOf(viewOnlyNavigator.addAccountRoute())) } }
            },
            onBack = { owner?.let { routeFrom(it) { NavigationCommand.Back } } },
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
        owner: WalletsActionOwner?,
    ): AccountListEntry {
        val uuid = account.sdkAccount.accountUuid
        return AccountListEntry(
            kind =
                when (account) {
                    is ZodlAccount -> AccountListKind.ZODL
                    is KeystoneAccount -> AccountListKind.KEYSTONE
                    is LedgerAccount -> AccountListKind.LEDGER
                    is ViewOnlyAccount -> AccountListKind.VIEW_ONLY
                },
            icon = icon,
            name = account.name,
            balance = account.ownedTotal(),
            isSelected = account.isSelected,
            onClick = onAccountClicks.getOrPut(uuid) { { owner?.let { selectAccount(uuid, it) } } },
            onOptionsClick = if (account is ZodlAccount) null else {
                onOptionsClicks.getOrPut(uuid) { { owner?.let { openOptions(uuid, it) } } }
            },
        )
    }

    /**
     * Selects the account and closes the screen. The account is looked up when the row is tapped,
     * so the selection always uses its current state.
     */
    private fun selectAccount(uuid: AccountUuid, owner: WalletsActionOwner) {
        if (selectionJob?.isActive == true || savedSelection.value != null || !owner.permits()) return
        val account = findAccount(uuid) ?: return
        selectionFailure.value = null
        selectionJob = viewModelScope.launch {
            val job = currentCoroutineContext().job
            try {
                selectWalletAccount.selectIfAllowed(account, owner.generation) {
                    job.isActive && owner.permits() && findAccount(uuid) != null
                }?.let { revision -> savedSelection.value = SavedSelection(uuid, owner, revision) }
            } catch (_: IOException) {
                if (job.isActive && owner.retainsWallet() && findAccount(uuid) != null) {
                    selectionFailure.value = SelectionFailure(uuid, owner)
                }
            }
        }
    }

    private suspend fun finishSelection(saved: SavedSelection, owner: WalletsActionOwner) {
        val stillSelected = {
            savedSelection.value === saved && selectWalletAccount.selectionRevision == saved.revision &&
                findAccount(saved.uuid) != null
        }
        if (!saved.owner.retainsEntry(owner) || !stillSelected()) {
            savedSelection.compareAndSet(saved, null)
            return
        }
        if (!owner.permits()) return
        val delivered = navigationRouter.deliverFromVisit(owner.entryId, { owner.permits() && stillSelected() }) {
            NavigationCommand.Back
        }
        if (delivered || owner.permits()) {
            savedSelection.compareAndSet(saved, null)
        }
    }

    private fun renderSelectionError(failure: SelectionFailure, owner: WalletsActionOwner): AlertDialogState {
        val stillCurrent = { owner.permits() && selectionFailure.value === failure }
        val dismiss = { if (stillCurrent()) selectionFailure.value = null }
        return AlertDialogState(
            title = stringRes(R.string.account_list_selection_error_title),
            text = stringRes(R.string.account_list_selection_error_message),
            confirmButtonState = ButtonState(
                text = stringRes(R.string.account_list_selection_retry),
                onClick = { if (stillCurrent()) selectAccount(failure.uuid, owner) },
            ),
            dismissButtonState = ButtonState(
                text = stringRes(co.electriccoin.zcash.ui.design.R.string.general_cancel),
                onClick = dismiss,
            ),
            onDismissRequest = dismiss,
        )
    }

    private fun openOptions(uuid: AccountUuid, owner: WalletsActionOwner) {
        if (findAccount(uuid) == null) return
        routeFrom(owner) {
            val route = when (findAccount(uuid)) {
                is ViewOnlyAccount -> EditAccountArgs(accountKeyId = uuid.toStorageKeyId())
                is KeystoneAccount, is LedgerAccount -> WalletOptionsArgs(accountKeyId = uuid.toStorageKeyId())
                is ZodlAccount, null -> return@routeFrom null
            }
            NavigationCommand.Forward(listOf(route))
        }
    }

    private fun routeFrom(owner: WalletsActionOwner, command: () -> NavigationCommand?) {
        if (!owner.permits()) return
        selectionJob?.cancel()
        savedSelection.value = null
        selectionFailure.value = null
        navigationRouter.navigateFromVisit(owner.entryId, owner::permits, command)
    }

    private fun findAccount(uuid: AccountUuid) = accounts.value?.firstOrNull { it.sdkAccount.accountUuid == uuid }

    private class SelectionFailure(val uuid: AccountUuid, val owner: WalletsActionOwner)
    private class SavedSelection(val uuid: AccountUuid, val owner: WalletsActionOwner, val revision: Long)
}

internal data class WalletsVisit(val entryId: String, val visit: ScreenVisit)

internal data class WalletsActionOwner(
    private val visit: WalletsVisit,
    private val appAccess: AppAccessSession,
    private val grant: AppAccessSession.Grant?,
    private val walletAccess: WalletWriteAccess,
    val generation: Long,
) {
    val entryId get() = visit.entryId

    fun permits() = visit.visit.isCurrent() && retainsWallet()

    fun retainsWallet() = appAccess.permits(grant) && walletAccess.permits(generation)

    fun retainsEntry(current: WalletsActionOwner) = entryId == current.entryId && retainsWallet()
}

internal fun walletActionOwners(
    visits: StateFlow<WalletsVisit?>,
    appAccess: AppAccessSession,
    walletAccess: WalletWriteAccess,
) = combine(visits, appAccess.grant, walletAccess.admissionChanges) { visit, grant, _ ->
    visit?.let { WalletsActionOwner(it, appAccess, grant, walletAccess, walletAccess.token()) }
}
