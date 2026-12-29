package co.electriccoin.zcash.ui.screen.exportdata

import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.datasource.ConfirmedAccountSelection
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.repository.BiometricRepository
import co.electriccoin.zcash.ui.common.repository.BiometricsCancelledException
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest

class ExportApprovalTest {
    private val access = AppAccessSession().apply { unlock() }
    private val wallet = WalletWriteAccess()
    private val biometrics = mockk<BiometricRepository>(relaxed = true)
    private var selected = true
    private val account = mockk<WalletAccount> {
        every { isSelected } returns true
        every { isSpendable } returns true
    }
    private val accounts = mockk<AccountDataSource> {
        every { allAccounts } returns MutableStateFlow(listOf(account))
        every { selectionChecks } returns flowOf(Unit)
        coEvery { confirmSelection(account) } returns ConfirmedAccountSelection { selected }
    }
    private val approval = ExportApproval(access, accounts, wallet, biometrics)

    @Test
    fun eachDestinationNeedsItsOwnPromptAndALiveSession() = runTest {
        var resumed = true
        coEvery { biometrics.requestBiometrics(any()) } coAnswers { resumed = false }
        val first = assertNotNull(approval.request(ExportKind.HISTORY) { resumed })
        assertTrue(first())
        access.lock()
        access.unlock()
        assertFalse(first())
        approval.awaitRevocation(first)
        val next = assertNotNull(approval.request(ExportKind.HISTORY) { true })
        val database = assertNotNull(approval.request(ExportKind.PRIVATE_DATA) { true })
        coVerify(exactly = 3) { biometrics.requestBiometrics(any()) }
        wallet.beginReset()
        assertFalse(next())
        assertFalse(database())
    }

    @Test
    fun noPromptForRetiredVisitOrViewOnlyDatabase() = runTest {
        assertNull(approval.request(ExportKind.HISTORY) { false })
        every { account.isSpendable } returns false
        assertNull(approval.request(ExportKind.PRIVATE_DATA) { true })
        coVerify(exactly = 0) { biometrics.requestBiometrics(any()) }
        assertNotNull(approval.request(ExportKind.HISTORY) { true })
    }

    @Test
    fun authenticationCannotCrossAnAccountChangeOrCancellation() = runTest {
        coEvery { biometrics.requestBiometrics(any()) } coAnswers { selected = false }
        assertNull(approval.request(ExportKind.HISTORY) { true })
        selected = true
        coEvery { biometrics.requestBiometrics(any()) } throws BiometricsCancelledException()
        assertNull(approval.request(ExportKind.PRIVATE_DATA) { true })
        coEvery { accounts.confirmSelection(account) } throws IllegalStateException()
        assertNull(approval.request(ExportKind.HISTORY) { true })
        coEvery { accounts.confirmSelection(account) } throws CancellationException()
        assertNull(approval.request(ExportKind.HISTORY) { true })
    }

    @Test
    fun interruptedShareAllowsRetryButCancellationOfTheScreenStillPropagates() = runTest {
        val interrupted = runCatchingWhileActive<Boolean> { throw CancellationException("SDK interrupted") }
        assertFalse(interrupted.getOrDefault(false))
        assertTrue(runCatchingWhileActive { true }.getOrThrow())
        assertFailsWith<AssertionError> {
            runCatchingWhileActive<Boolean> { throw AssertionError("fatal") }
        }
        assertFailsWith<CancellationException> {
            coroutineScope {
                cancel()
                runCatchingWhileActive<Boolean> { throw CancellationException("left screen") }
                error("screen cancellation swallowed")
            }
        }
    }
}
