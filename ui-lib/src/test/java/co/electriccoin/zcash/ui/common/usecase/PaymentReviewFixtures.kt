package co.electriccoin.zcash.ui.common.usecase

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.ledger.LedgerProposalPipeline
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletActionAccess
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.KeystoneProposalRepository
import co.electriccoin.zcash.ui.common.repository.ZashiProposalRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf

internal fun paymentReviewFixture(
    accounts: AccountDataSource,
    router: NavigationRouter,
    software: ZashiProposalRepository,
    keystone: KeystoneProposalRepository = mockk(relaxed = true),
    ledger: LedgerProposalPipeline = mockk(relaxed = true),
    wallet: WalletWriteAccess = WalletWriteAccess(),
    appAccess: AppAccessSession = AppAccessSession().apply { unlock() },
    reviews: ReviewedPaymentStore = ReviewedPaymentStore(accounts, WalletActionAccess(appAccess, wallet, accounts)),
) = PreparePaymentReviewUseCase(
    accounts, appAccess, wallet, router, software, keystone, ledger, reviews,
)

internal fun selectedPaymentAccount(account: WalletAccount): AccountDataSource = mockk {
    every { allAccounts } returns MutableStateFlow(listOf(account))
    every { signingAuthorityChanges } returns flowOf(Unit)
    coEvery { confirmSelection(account) } returns ConfirmedAccountSelection({ true }, { true })
}

internal fun paymentTestRouter(entryId: String) = mockk<NavigationRouter>(relaxed = true) {
    every { activeEntry } returns MutableStateFlow(ActiveNavigationEntry(entryId, null))
    every { custom(any()) } answers {
        val entry = mockk<NavBackStackEntry> { every { id } returns entryId }
        val command = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()(entry)
        (command as? NavigationCommand.ForEntry)?.acknowledge(false)
    }
}
