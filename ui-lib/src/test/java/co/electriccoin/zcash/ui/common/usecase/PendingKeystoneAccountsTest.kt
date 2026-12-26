package co.electriccoin.zcash.ui.common.usecase

import androidx.lifecycle.viewModelScope
import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.provider.KeystoneSDKProvider
import co.electriccoin.zcash.ui.screen.connecthw.HWWalletEnrollment
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.SelectKeystoneAccount
import co.electriccoin.zcash.ui.screen.selectkeystoneaccount.viewmodel.SelectKeystoneAccountViewModel
import com.keystone.module.ZcashAccounts
import com.sparrowwallet.hummingbird.UR
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertSame

class PendingKeystoneAccountsTest {
    private val pending = PendingKeystoneAccounts()
    private val parsed = mockk<ZcashAccounts> { every { accounts } returns listOf(mockk()) }
    private val sdk = mockk<KeystoneSDKProvider>()
    private val router = mockk<NavigationRouter>(relaxed = true)
    private val scanner = ParseKeystoneSignInRequestUseCase(router, sdk, pending)

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellingAddressDerivationCannotReplaceTheScreenWithAnError() = runTest {
        val main = UnconfinedTestDispatcher(testScheduler)
        Dispatchers.setMain(main)
        try {
            val address = CompletableDeferred<String>()
            val id = pending.begin(parsed)
            val vm = SelectKeystoneAccountViewModel(
                SelectKeystoneAccount(id),
                pending,
                mockk { coEvery { this@mockk.invoke(any()) } coAnswers { address.await() } },
                NavigateToErrorUseCase(router),
                router,
            )
            backgroundScope.launch(main) { vm.state.collect() }
            val button = checkNotNull(vm.state.value).positiveButtonState
            assertFalse(button.isEnabled)
            button.onClick()
            vm.viewModelScope.cancel()
            verify(exactly = 0) { router.forward(*anyVararg()) }
            verify(exactly = 0) { router.replace(*anyVararg()) }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun navigationContainsOnlyTheScanReference() = runTest {
        prepareFrame()
        val routes = routeRecorder()
        assertTrue(scanner.scanEnrollment("frame", "scanner", "visit") { true }.isFinished)

        val id = routes.single().scanId
        assertEquals(id, UUID.fromString(id).toString())
        assertSame(parsed, pending.get(id))
        val enrollment: HWWalletEnrollment = HWWalletEnrollment.Keystone(id)
        assertFalse(Json.encodeToString(routes.single()).contains(qr.toString()))
        assertFalse(Json.encodeToString(enrollment).contains(qr.toString()))
        assertNull(PendingKeystoneAccounts().get(id))
    }

    @Test
    fun anOldScreenCannotRemoveAnIdenticalRescan() {
        val old = pending.begin(parsed)
        val next = pending.begin(parsed)
        pending.clear(old)
        assertNull(pending.get(old))
        assertSame(parsed, pending.get(next))
        pending.clear(next)
        assertNull(pending.get(next))
    }

    @Test
    fun emptyScansStayOnTheScanner() = runTest {
        every { parsed.accounts } returns emptyList()
        prepareFrame()
        assertFailsWith<InvalidKeystoneSignInQRException> {
            scanner.scanEnrollment("frame", "scanner", "visit") { true }
        }
        verify(exactly = 0) { router.custom(any()) }
    }

    @Test
    fun lockBeforeDeliveryCannotRetainKeysOrPreventTheNextScan() = runTest {
        prepareFrame()
        val previous = pending.begin(parsed)
        var unlocked = true
        val routes = routeRecorder { unlocked = false }
        assertFailsWith<IllegalStateException> {
            scanner.scanEnrollment("frame", "scanner", "visit") { unlocked }
        }
        assertTrue(routes.isEmpty())
        assertSame(parsed, pending.get(previous))
        verify { sdk.resetQRDecoder() }
        val retry = routeRecorder()
        assertTrue(scanner.scanEnrollment("frame", "scanner", "visit") { true }.isFinished)
        assertSame(parsed, pending.get(retry.single().scanId))
    }

    private val qr = UR.fromBytes("zcash-accounts", "fixture".encodeToByteArray())

    private fun prepareFrame() {
        every { sdk.decodeQR("frame") } returns mockk {
            every { ur } returns qr
            every { progress } returns 100
        }
        every { sdk.parseZcashAccounts(qr) } returns parsed
        every { sdk.resetQRDecoder() } returns Unit
    }

    private fun routeRecorder(beforeDelivery: () -> Unit = {}): List<SelectKeystoneAccount> {
        val entry = mockk<NavBackStackEntry> { every { this@mockk.id } returns "scanner" }
        val routes = mutableListOf<SelectKeystoneAccount>()
        every { router.custom(any()) } answers {
            val build = firstArg<(NavBackStackEntry?) -> NavigationCommand?>()
            val command = build(entry) as NavigationCommand.FromEntry
            beforeDelivery()
            val delivered = command.resolve(entry) as? NavigationCommand.Replace
            if (delivered != null) routes.add(delivered.routes.single() as SelectKeystoneAccount)
        }
        return routes
    }
}
