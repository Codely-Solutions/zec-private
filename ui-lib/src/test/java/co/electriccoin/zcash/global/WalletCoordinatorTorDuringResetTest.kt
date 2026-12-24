package co.electriccoin.zcash.global

import android.content.Context
import cash.z.ecc.android.sdk.model.PersistableWallet
import co.electriccoin.zcash.ui.common.provider.WalletSdkRead
import co.electriccoin.zcash.ui.screen.deletewallet.ResetProgressStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class WalletCoordinatorTorDuringResetTest {
    @get:Rule
    val temporary = TemporaryFolder()

    @Test
    fun savingOppositeModeWithdrawsWalletUntilProcessRestart() = runTest {
        for (initial in listOf(false, true)) {
            val gate = WalletSdkTransportGate()
            val generation = MutableStateFlow(0L)
            val suppressed = MutableStateFlow(false)
            val saved = MutableStateFlow<Boolean?>(initial)
            val wallet = mockk<PersistableWallet>()
            val wallets = MutableStateFlow(WalletSdkRead(0L, wallet))
            val modes = mutableListOf<Boolean?>()
            val delivered = mutableListOf<PersistableWallet?>()
            backgroundScope.launch {
                gate.walletInput(gate.walletDecisions(wallets, generation, suppressed), generation, suppressed)
                    .collect { delivered += it }
            }
            backgroundScope.launch {
                gate.transportInput({ saved }, generation, suppressed).collect { modes += it }
            }
            runCurrent()
            assertEquals(wallet, delivered.last())
            gate.saveMode(initial) { saved.value = initial }
            assertFalse(gate.restartRequired.value)
            gate.saveMode(!initial) {
                kotlin.test.assertFailsWith<IllegalStateException> { gate.requireAccess() }
                saved.value = !initial
            }
            runCurrent()
            assertTrue(gate.restartRequired.value)
            assertFalse(gate.isVerified(0L))
            assertEquals(null, delivered.last())
            assertEquals(listOf<Boolean?>(initial), modes)
            kotlin.test.assertFailsWith<IllegalStateException> { gate.requireAccess() }
        }
    }

    @Test
    fun restoredWalletWaitsForMatchingModeEvenIfWalletListenerFiresFirst() = runTest {
        val gate = WalletSdkTransportGate()
        val generation = MutableStateFlow(0L)
        val suppressed = MutableStateFlow(false)
        val saved = MutableStateFlow<Boolean?>(false)
        val wallet = mockk<PersistableWallet>()
        val wallets = MutableStateFlow(WalletSdkRead(0L, wallet, expectedTor = true))
        val delivered = mutableListOf<PersistableWallet?>()
        backgroundScope.launch {
            gate.walletInput(gate.walletDecisions(wallets, generation, suppressed), generation, suppressed)
                .collect { delivered += it }
        }
        backgroundScope.launch { gate.transportInput({ saved }, generation, suppressed).collect {} }
        runCurrent()
        assertTrue(delivered.all { it == null })
        saved.value = true
        runCurrent()
        assertEquals(wallet, delivered.last())
    }

    @Test
    fun coldResetWithdrawsWalletWithoutReadingEncryptedTorSetting() = runTest {
        val gate = WalletSdkTransportGate()
        val generation = MutableStateFlow(0L)
        val suppressed = MutableStateFlow(true)
        val saved = MutableSharedFlow<WalletSdkRead>(replay = 1)
        var openedWalletReads = 0
        val wallets = flow {
            openedWalletReads++
            emitAll(saved)
        }
        val actual = MutableStateFlow<Boolean?>(false)
        var openedTorReads = 0
        val modeSent = mutableListOf<Boolean?>()
        val walletSent = mutableListOf<PersistableWallet?>()
        backgroundScope.launch {
            gate.walletInput(gate.walletDecisions(wallets, generation, suppressed), generation, suppressed)
                .collect { walletSent += it }
        }
        backgroundScope.launch {
            gate.transportInput({
                openedTorReads++
                actual
            }, generation, suppressed).collect { modeSent += it }
        }
        runCurrent()
        assertEquals(listOf<Boolean?>(true), modeSent)
        assertEquals(0, openedWalletReads)
        assertEquals(0, openedTorReads)
        assertTrue(walletSent.isNotEmpty() && walletSent.all { it == null })
        assertFalse(gate.isVerified(0L))

        suppressed.value = false
        runCurrent()
        assertEquals(listOf<Boolean?>(true, false), modeSent)
        assertTrue(gate.isVerified(0L))
        assertEquals(1, openedWalletReads)
        assertEquals(1, openedTorReads)
        val wallet = mockk<PersistableWallet>()
        saved.emit(WalletSdkRead(0L, wallet))
        runCurrent()
        assertEquals(wallet, walletSent.last())

        suppressed.value = true
        runCurrent()
        actual.value = true
        runCurrent()
        assertEquals(1, openedTorReads)
        assertEquals(listOf<Boolean?>(true, false), modeSent)
        assertEquals(null, walletSent.last())
    }

    @Test
    fun unreadableChoiceWithholdsTheWalletAndOnlyCurrentRetryCanReadmitIt() = runTest {
        val gate = WalletSdkTransportGate()
        val generation = MutableStateFlow(0L)
        val suppressed = MutableStateFlow(false)
        val wallet = mockk<PersistableWallet>()
        val wallets = MutableStateFlow(WalletSdkRead(0L, wallet))
        val modeSent = mutableListOf<Boolean?>()
        val timeline = mutableListOf<String>()
        val acceptMode = CompletableDeferred<Unit>()
        var canRead = false
        backgroundScope.launch {
            gate.walletInput(gate.walletDecisions(wallets, generation, suppressed), generation, suppressed)
                .collect { timeline += if (it == null) "wallet withheld" else "wallet admitted" }
        }
        backgroundScope.launch {
            gate.transportInput({
                flow {
                    if (!canRead) throw IOException("Test preference unavailable")
                    emit(null)
                }
            }, generation, suppressed).collect {
                if (it == null) acceptMode.await()
                modeSent += it
                timeline += "mode delivered"
            }
        }
        runCurrent()
        assertEquals(WalletSdkTransportRead(0L, verified = false), gate.readiness.value)
        assertTrue(modeSent.isEmpty())
        assertTrue(timeline.isNotEmpty() && timeline.all { it == "wallet withheld" })

        suppressed.value = true
        runCurrent()
        assertEquals(listOf<Boolean?>(true), modeSent)
        assertFalse(gate.isVerified(0L))
        assertFalse("wallet admitted" in timeline)

        suppressed.value = false
        generation.value = 1L
        runCurrent()
        assertEquals(WalletSdkTransportRead(1L, verified = false), gate.readiness.value)
        assertFalse("wallet admitted" in timeline)

        canRead = true
        generation.value = 2L
        runCurrent()
        assertFalse(gate.isVerified(2L))
        assertFalse("wallet admitted" in timeline)

        wallets.value = WalletSdkRead(2L, wallet)
        runCurrent()
        assertFalse(gate.isVerified(2L))
        assertFalse("wallet admitted" in timeline)
        assertEquals(listOf<Boolean?>(true), modeSent)

        acceptMode.complete(Unit)
        runCurrent()
        assertTrue(gate.isVerified(2L))
        assertEquals(listOf<Boolean?>(true, null), modeSent)
        assertEquals("wallet admitted", timeline.last())
        assertTrue(timeline.lastIndexOf("mode delivered") in 0 until timeline.lastIndex)

        canRead = false
        generation.value = 3L
        runCurrent()
        assertEquals(WalletSdkTransportRead(3L, verified = false), gate.readiness.value)
        assertEquals("wallet withheld", timeline.last())
        assertEquals(listOf<Boolean?>(true, null), modeSent)
    }

    @Test
    fun migrationPauseSurvivesTransportWithdrawalAndDelayedWalletRead() = runTest {
        val context = mockk<Context> {
            every { noBackupFilesDir } returns temporary.root
        }
        val reset = ResetProgressStore(context, directorySync = {})
        val wallet = mockk<PersistableWallet>()
        val availableWallet = MutableStateFlow<PersistableWallet?>(null)
        val migrationPaused = MutableSharedFlow<Boolean>()
        val values = mutableListOf<Boolean>()
        var reads = 0
        backgroundScope.launch {
            observeWalletMigrationSyncBlock(availableWallet, reset) {
                check(it === wallet)
                reads++
                if (reads == 1) flowOf(false) else migrationPaused
            }.collect { values += it }
        }
        runCurrent()
        assertEquals(listOf(true), values)
        availableWallet.value = wallet
        runCurrent()
        assertEquals(listOf(true, false), values)

        availableWallet.value = null
        runCurrent()
        availableWallet.value = wallet
        runCurrent()
        assertEquals(2, reads)
        assertEquals(listOf(true, false, true), values)
        migrationPaused.emit(true)
        runCurrent()
        assertEquals(listOf(true, false, true), values)
    }
}
