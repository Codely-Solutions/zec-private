package co.electriccoin.zcash.ui.common.usecase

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
import co.electriccoin.zcash.ui.screen.signkeystonetransaction.SignKeystoneTransactionArgs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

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

    operator fun invoke(closeCurrentScreen: Boolean, matches: (WalletAccount) -> Boolean) {
        val unlocked = access.capture()
        if (job?.isActive == true || unlocked == null) return
        val account = selectedAccount(matches) ?: return
        val revision = accountDataSource.selectionRevision
        val current = { unlocked() && revision == accountDataSource.selectionRevision }
        // Only the initiating tap owns this dialog. Never send Back after waiting for the engine.
        if (account is ZodlAccount && closeCurrentScreen) navigationRouter.back()
        job =
            scope.launch {
                if (!current()) return@launch
                if (account !is ZodlAccount) messageAvailabilityDataSource.onShieldingInitiated()
                if (!current()) return@launch

                when (account) {
                    is KeystoneAccount -> {
                        createKeystoneShieldProposal()
                    }

                    is LedgerAccount -> {
                        createLedgerShieldProposal()
                    }

                    is ViewOnlyAccount -> {
                        navigateToError(
                            ErrorArgs.General(
                                AccountOperationUnsupportedException.viewOnly()
                            )
                        )
                    }

                    is ZodlAccount -> shieldZashiFunds(account, current)
                }
            }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun shieldZashiFunds(account: ZodlAccount, current: () -> Boolean) {
        val selection =
            try {
                accountDataSource.confirmSelection(account)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (current()) navigateToError(ErrorArgs.ShieldingGeneralError(e))
                return
            }
        val permitted = { current() && selection?.canOperate() == true }
        if (!permitted()) {
            // Account rows can outlive their synchronizer during a reconnect. Keep the banner actionable.
            if (current()) showShieldUnavailable()
            return
        }
        messageAvailabilityDataSource.onShieldingInitiated()
        try {
            when (val result = zashiProposalRepository.submitShield(account, permitted)) {
                is SubmitResult.Failure,
                is SubmitResult.GrpcFailure,
                is SubmitResult.Error,
                is SubmitResult.Partial -> {
                    if (current()) navigateToError(ErrorArgs.ShieldingError(result))
                }

                is SubmitResult.Success -> {
                    // do nothing
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (permitted()) {
                navigateToError(ErrorArgs.ShieldingGeneralError(e))
            } else if (current()) {
                showShieldUnavailable()
            }
        }
    }

    private fun showShieldUnavailable() {
        navigateToError(ErrorArgs.ShieldingError(SubmitResult.Error(IllegalStateException("Shielding unavailable"))))
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun createKeystoneShieldProposal() {
        try {
            keystoneProposalRepository.createShieldProposal()
            keystoneProposalRepository.createPCZTFromProposal()
            navigationRouter.forward(SignKeystoneTransactionArgs)
        } catch (e: Exception) {
            keystoneProposalRepository.clear()
            navigateToError(ErrorArgs.ShieldingGeneralError(e))
        }
    }

    /**
     * A cancelled shield drops its half-made proposal, as nothing but the sign sheet would hold it,
     * and propagates the cancellation instead of reporting it as a shielding error.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun createLedgerShieldProposal() {
        try {
            ledgerProposalPipeline.createShieldProposal()
            ledgerProposalPipeline.createPCZTFromProposal()
            ledgerNavigator.forwardToSign()
        } catch (e: CancellationException) {
            ledgerProposalPipeline.clear()
            throw e
        } catch (e: Exception) {
            ledgerProposalPipeline.clear()
            navigateToError(ErrorArgs.ShieldingGeneralError(e))
        }
    }
}
