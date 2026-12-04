package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.migration.MigrationAppHooks
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import co.electriccoin.zcash.ui.common.repository.BiometricsFailureException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Account removal authenticates and delegates selection cleanup to the account data source.
 * Metadata stays with Reset Zodl.
 */
class RemoveViewOnlyAccountUseCaseTest {
    private val zodl = ViewOnlyAccountFixtures.zodl(isSelected = false)

    private val accountDataSource = mockk<AccountDataSource>(relaxed = true) {
        coEvery { deleteAccountIfAuthorized(any(), any()) } answers { secondArg<() -> Boolean>()() }
    }

    private val biometricRepository = mockk<BiometricRepository>(relaxed = true)

    private val migrationAppHooks = mockk<MigrationAppHooks>(relaxed = true)
    private val walletWriteAccess = WalletWriteAccess()
    private var grantIsCurrent = true
    private val appAccessSession = mockk<AppAccessSession> {
        every { captureCurrentGrant() } returns { grantIsCurrent }
    }

    @Test
    fun aSelectedAccountIsRemovedAfterAuthenticationWithoutOverwritingSelection() =
        runTest {
            val viewOnly = ViewOnlyAccountFixtures.viewOnly(isSelected = true)

            val removed = useCase(listOf(zodl, viewOnly))(ViewOnlyAccountFixtures.viewOnlyKeyId) { true }

            assertTrue(removed)
            coVerifyOrder {
                biometricRepository.requestBiometrics(any())
                accountDataSource.deleteAccountIfAuthorized(viewOnly, any())
                migrationAppHooks.cancelMigrationWork(ViewOnlyAccountFixtures.viewOnlyKeyId)
            }
            coVerify(exactly = 0) { accountDataSource.selectAccount(any<WalletAccount>()) }
        }

    @Test
    fun anAccountThatWasNotSelectedLeavesTheSelectionAlone() =
        runTest {
            val viewOnly = ViewOnlyAccountFixtures.viewOnly(isSelected = false)

            useCase(listOf(ViewOnlyAccountFixtures.zodl(isSelected = true), viewOnly))(
                ViewOnlyAccountFixtures.viewOnlyKeyId
            ) { true }

            coVerify(exactly = 1) { accountDataSource.deleteAccountIfAuthorized(viewOnly, any()) }
            coVerify(exactly = 0) { accountDataSource.selectAccount(any<WalletAccount>()) }
        }

    @Test
    fun aDismissedAuthenticationRemovesNothing() =
        runTest {
            coEvery { biometricRepository.requestBiometrics(any()) } throws BiometricsCancelledException()
            val remove = useCase(listOf(zodl, ViewOnlyAccountFixtures.viewOnly()))

            assertFailsWith<BiometricsCancelledException> {
                remove(ViewOnlyAccountFixtures.viewOnlyKeyId) { true }
            }

            coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
            coVerify(exactly = 0) { migrationAppHooks.cancelMigrationWork(any()) }
        }

    @Test
    fun aFailedAuthenticationRemovesNothing() =
        runTest {
            coEvery { biometricRepository.requestBiometrics(any()) } throws BiometricsFailureException()
            val remove = useCase(listOf(zodl, ViewOnlyAccountFixtures.viewOnly()))

            assertFailsWith<BiometricsFailureException> {
                remove(ViewOnlyAccountFixtures.viewOnlyKeyId) { true }
            }

            coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
        }

    @Test
    fun theZodlAccountIsNeverRemoved() =
        runTest {
            val removed = useCase(listOf(zodl, ViewOnlyAccountFixtures.viewOnly()))(
                ViewOnlyAccountFixtures.zodlKeyId
            ) { true }

            assertFalse(removed)
            coVerify(exactly = 0) { biometricRepository.requestBiometrics(any()) }
            coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
        }

    @Test
    fun aMissingAccountRemovesNothing() =
        runTest {
            val removed = useCase(listOf(zodl))(ViewOnlyAccountFixtures.viewOnlyKeyId) { true }

            assertFalse(removed)
            coVerify(exactly = 0) { biometricRepository.requestBiometrics(any()) }
            coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
        }

    @Test
    fun revokingTheGrantAtTheStorageBoundaryLeavesTheAccountAndItsWork() = runTest {
        val viewOnly = ViewOnlyAccountFixtures.viewOnly()
        coEvery { accountDataSource.deleteAccountIfAuthorized(viewOnly, any()) } answers {
            grantIsCurrent = false
            secondArg<() -> Boolean>()()
        }

        assertFalse(useCase(listOf(viewOnly))(ViewOnlyAccountFixtures.viewOnlyKeyId) { true })

        coVerify(exactly = 0) { migrationAppHooks.cancelMigrationWork(any()) }
    }

    @Test
    fun replacementWalletDuringAuthenticationRejectsRemoval() = runTest {
        coEvery { biometricRepository.requestBiometrics(any()) } coAnswers {
            walletWriteAccess.replaceWallet {}
        }

        assertFalse(useCase(listOf(ViewOnlyAccountFixtures.viewOnly()))(ViewOnlyAccountFixtures.viewOnlyKeyId) { true })

        coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
        coVerify(exactly = 0) { migrationAppHooks.cancelMigrationWork(any()) }
    }

    @Test
    fun cleanupFailureDoesNotReportAnAlreadyRemovedAccountAsPresent() = runTest {
        coEvery { migrationAppHooks.cancelMigrationWork(any()) } throws IllegalStateException("Scheduler unavailable")

        assertTrue(useCase(listOf(ViewOnlyAccountFixtures.viewOnly()))(ViewOnlyAccountFixtures.viewOnlyKeyId) { true })
    }

    @Test
    fun anUnavailableAccountListReturnsWithoutStartingAuthentication() = runTest {
        assertFalse(useCase(null)(ViewOnlyAccountFixtures.viewOnlyKeyId) { true })

        coVerify(exactly = 0) { biometricRepository.requestBiometrics(any()) }
        coVerify(exactly = 0) { accountDataSource.deleteAccountIfAuthorized(any(), any()) }
    }

    private fun useCase(accounts: List<WalletAccount>?) =
        RemoveViewOnlyAccountUseCase(
            getViewOnlyAccount =
                GetViewOnlyAccountUseCase(ViewOnlyAccountFixtures.getWalletAccounts(MutableStateFlow(accounts))),
            accountDataSource = accountDataSource,
            biometricRepository = biometricRepository,
            migrationAppHooks = migrationAppHooks,
            appAccessSession = appAccessSession,
            walletWriteAccess = walletWriteAccess,
        )
}
