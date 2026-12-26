package co.electriccoin.zcash.ui.common.usecase

import androidx.lifecycle.viewModelScope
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
import io.mockk.slot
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
        val qr = UR.fromBytes("zcash-accounts", "fixture".encodeToByteArray())
        every { sdk.parseZcashAccounts(qr) } returns parsed
        scanner.onSuccess(qr)

        val route = slot<SelectKeystoneAccount>()
        verify { router.replace(capture(route)) }
        val id = route.captured.scanId
        assertEquals(id, UUID.fromString(id).toString())
        assertSame(parsed, pending.get(id))
        val enrollment: HWWalletEnrollment = HWWalletEnrollment.Keystone(id)
        assertFalse(Json.encodeToString(route.captured).contains(qr.toString()))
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
        every { sdk.parseZcashAccounts(any()) } returns parsed
        assertFailsWith<InvalidKeystoneSignInQRException> { scanner.onSuccess(mockk()) }
        verify(exactly = 0) { router.replace(*anyVararg()) }
    }
}
