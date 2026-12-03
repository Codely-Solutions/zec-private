package co.electriccoin.zcash.ui.screen.connecthw

import androidx.lifecycle.viewModelScope
import cash.z.ecc.android.sdk.model.Account
import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.common.usecase.CreateHWWalletAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.CreateKeystoneAccountUseCase
import co.electriccoin.zcash.ui.common.usecase.EditAccountFixtures
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveArgs
import co.electriccoin.zcash.ui.screen.connecthw.neworactive.HWNewOrActiveVM
import com.keystone.module.ZcashAccounts
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class HWEnrollmentGrantTest {
    @AfterTest
    fun resetDispatcher() = Dispatchers.resetMain()

    @Test
    fun relockDuringPreparationRefusesTheOldImportAndKeepsThePairingForANewTap() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val appAccess = AppAccessSession().apply { unlock() }
        val active = MutableStateFlow<ActiveNavigationEntry?>(ActiveNavigationEntry("enroll", null))
        val router = mockk<NavigationRouter>(relaxed = true) {
            every { activeEntry } returns active
            every { pendingNavigation } returns null
        }
        val wallet = WalletWriteAccess()
        val access = EditAccountFixtures.enrollmentAccess(wallet)
        val synchronizer = mockk<SynchronizerProvider>(relaxed = true)
        val created = mockk<Account>()
        val accounts = mockk<AccountDataSource> {
            coEvery { importKeystoneAccount(any(), any(), any(), any(), null) } returns created
            coEvery { selectAccount(created) } returns Unit
        }
        val keystone = KeystoneEnrollmentSession(access)
        val pairing = mockk<ZcashAccounts>(relaxed = true) {
            every { this@mockk.accounts } returns listOf(mockk(relaxed = true))
        }
        val enrollment = HWWalletEnrollment.Keystone(EditAccountFixtures.startKeystone(keystone, pairing))
        val createAccount = CreateHWWalletAccountUseCase(
            keystone, CreateKeystoneAccountUseCase(accounts, synchronizer, access),
            mockk(), mockk(), router, appAccess,
        )
        val vm = HWNewOrActiveVM(
            HWNewOrActiveArgs(enrollment), createAccount, router, mockk(), mockk(), "enroll",
        )
        try {
            val releasePreparation = CompletableDeferred<Unit>()
            val hold = backgroundScope.launch {
                wallet.withSdkRecovery(wallet.token()) { releasePreparation.await() }
            }
            backgroundScope.launch { vm.state.collect {} }
            runCurrent()

            assertNotNull(vm.state.value.content).newDevice.onClick()
            runCurrent()
            assertTrue(assertNotNull(vm.state.value.content).newDevice.isLoading)
            appAccess.lock()
            appAccess.unlock()
            releasePreparation.complete(Unit)
            runCurrent()
            hold.join()

            assertNull(vm.state.value.error)
            assertTrue(createAccount.isReady(enrollment))
            coVerify(exactly = 0) { accounts.importKeystoneAccount(any(), any(), any(), any(), any()) }
            coVerify(exactly = 0) { accounts.selectAccount(any<Account>()) }
            verify(exactly = 0) { synchronizer.resetSynchronizer() }

            assertNotNull(vm.state.value.content).newDevice.onClick()
            runCurrent()
            coVerify(exactly = 1) { accounts.importKeystoneAccount(any(), any(), any(), any(), null) }
            coVerify(exactly = 1) { accounts.selectAccount(created) }
            verify(exactly = 1) { synchronizer.resetSynchronizer() }
        } finally {
            vm.viewModelScope.cancel()
            runCurrent()
        }
    }
}
