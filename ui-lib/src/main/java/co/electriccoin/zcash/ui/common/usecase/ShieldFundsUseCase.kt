package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.common.datasource.PaymentDraftOwner
import co.electriccoin.zcash.ui.common.datasource.ShieldTransactionProposal
import co.electriccoin.zcash.ui.common.repository.HardwarePaymentApprovalRepository
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.MessageAvailabilityDataSource
import co.electriccoin.zcash.ui.common.ledger.LedgerNavigator
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AccountOperationUnsupportedException
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.KeystoneAccount
import co.electriccoin.zcash.ui.common.model.LedgerAccount
import co.electriccoin.zcash.ui.common.model.SubmitResult
import co.electriccoin.zcash.ui.common.model.ViewOnlyAccount
import co.electriccoin.zcash.ui.common.model.ZodlAccount
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import co.electriccoin.zcash.ui.screen.error.ErrorArgs
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.BoundKeystoneSignArgs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal typealias ReviewShield = suspend (ShieldTransactionProposal, () -> Boolean) -> Boolean

class ShieldFundsUseCase(
    private val keystoneProposalRepository: KeystoneProposalRepository,
    private val ledgerProposalPipeline: LedgerProposalPipeline,
    private val ledgerNavigator: LedgerNavigator,
    private val zashiProposalRepository: ZashiProposalRepository,
    // The standalone balance preview has no wallet. Koin supplies the shared session in the app.
    private val access: AppAccessSession = AppAccessSession(),
    private val navigationRouter: NavigationRouter,
    private val accountDataSource: AccountDataSource,
    private val navigateToError: NavigateToErrorUseCase,
    private val messageAvailabilityDataSource: MessageAvailabilityDataSource,
) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())

    private var job: Job? = null

    private fun selectedAccount(matches: (WalletAccount) -> Boolean): WalletAccount? =
        accountDataSource.allAccounts.value?.singleOrNull { it.isSelected }?.takeIf(matches)

    internal operator fun invoke(
        review: ReviewShield,
        closeCurrentScreen: Boolean,
        matches: (WalletAccount) -> Boolean,
    ) {
        val unlocked = access.capture()
        if (job?.isActive == true || unlocked == null) return
        val account = selectedAccount(matches) ?: return
        val revision = accountDataSource.selectionRevision
        val current = { unlocked() && revision == accountDataSource.selectionRevision }
        val confirm = confirmation(review, account, closeCurrentScreen, matches)
        job =
            scope.launch {
                if (!current()) return@launch

                when (account) {
                    is KeystoneAccount, is LedgerAccount -> shieldHardware(account, current, matches, confirm)

                    is ViewOnlyAccount -> {
                        navigateToError(
                            ErrorArgs.General(
                                AccountOperationUnsupportedException.viewOnly()
                            )
                        )
                    }

                    is ZodlAccount -> shieldZashiFunds(account, current, matches, confirm)
                }
            }
    }

    private fun confirmation(
        review: ReviewShield,
        account: WalletAccount,
        closeCurrentScreen: Boolean,
        matches: (WalletAccount) -> Boolean,
    ): ReviewShield = { proposal, valid ->
        val live = { valid() && selectedAccount(matches) != null }
        val approved = live() && review(proposal, live) && live()
        if (approved && account is ZodlAccount) {
            if (closeCurrentScreen) navigationRouter.custom {
                NavigationCommand.FromEntry { NavigationCommand.Back.takeIf { live() } }
            }
            messageAvailabilityDataSource.onShieldingInitiated(account)
        }
        approved
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun shieldZashiFunds(
        account: ZodlAccount,
        current: () -> Boolean,
        matches: (WalletAccount) -> Boolean,
        confirm: ReviewShield,
    ) {
        var approved = false
        val reportable = { current() && (approved || selectedAccount(matches) != null) }
        val permitted = softwarePermission(account, current, reportable) ?: return
        try {
            val result = zashiProposalRepository.submitShield(account, {
                confirm(it, permitted).also { decision -> approved = decision }
            }, permitted)
            if (result != null && result !is SubmitResult.Success && current()) {
                navigateToError(ErrorArgs.ShieldingError(result, current))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!reportable()) return
            if (permitted()) {
                navigateToError(ErrorArgs.ShieldingGeneralError(e, reportable))
            } else {
                showShieldUnavailable(reportable)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun softwarePermission(
        account: ZodlAccount,
        current: () -> Boolean,
        reportable: () -> Boolean,
    ): (() -> Boolean)? {
        val selection =
            try {
                accountDataSource.confirmSelection(account)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (reportable()) navigateToError(ErrorArgs.ShieldingGeneralError(e, reportable))
                return null
            }
        val permitted = { current() && selection?.canOperate() == true }
        return if (permitted()) {
            permitted
        } else {
            // Account rows can outlive their synchronizer during a reconnect. Keep the banner actionable.
            if (reportable()) showShieldUnavailable(reportable)
            null
        }
    }

    private fun showShieldUnavailable(current: () -> Boolean) {
        val failure = SubmitResult.Error(IllegalStateException("Shielding unavailable"))
        navigateToError(ErrorArgs.ShieldingError(failure, current))
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun shieldHardware(
        account: WalletAccount,
        current: () -> Boolean,
        matches: (WalletAccount) -> Boolean,
        confirm: ReviewShield,
    ) {
        val repository = hardwareRepository(account)
        val live = { current() && selectedAccount(matches) != null }
        var prepared: ShieldTransactionProposal? = null
        val delivered = CompletableDeferred<Boolean>()
        try {
            val selection = accountDataSource.confirmSelection(account)
            val permitted = { current() && selection?.canOperate() == true }
            val owner = PaymentDraftOwner(account, null, permitted) { permitted() && live() }
            if (!permitted() && live()) showShieldUnavailable(current)
            owner.requireCurrent()
            val proposal = repository.prepareShield(owner).also { prepared = it }
            owner.requireCurrent()
            if (!confirm(proposal, permitted)) return
            owner.requireCurrent()
            val payments = repository.hardwarePayments
            val approval = payments.approve(proposal, account, null, permitted)
            val route = if (account is LedgerAccount) {
                ledgerNavigator.approvedSignRoute(approval.id)
            } else {
                BoundKeystoneSignArgs(approval.id)
            }
            deliverShield(account, route, delivered) { live() && payments.find(approval.id) === approval }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (live()) navigateToError(ErrorArgs.ShieldingGeneralError(e, current))
        } finally {
            if (delivered.complete(false)) prepared?.let(repository::clear)
        }
    }

    private fun hardwareRepository(account: WalletAccount): HardwarePaymentApprovalRepository =
        if (account is LedgerAccount) ledgerProposalPipeline else keystoneProposalRepository

    private suspend fun deliverShield(
        account: WalletAccount,
        route: Any,
        delivered: CompletableDeferred<Boolean>,
        current: () -> Boolean,
    ) {
        navigationRouter.custom {
            NavigationCommand.FromEntry {
                if (current() && delivered.complete(true)) {
                    messageAvailabilityDataSource.onShieldingInitiated(account)
                    NavigationCommand.Forward(listOf(route))
                } else {
                    null
                }
            }
        }
        withTimeoutOrNull(2.seconds) { delivered.await() }
    }
}
