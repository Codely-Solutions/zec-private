package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.global.WalletSdkTransportGate
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import io.ktor.client.engine.okhttp.OkHttp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A selected Tor failure must reach the caller without constructing a direct HTTP engine. */
class HttpClientProviderTorFailureTest {
    @Test
    fun unavailableWalletEndsTheTorWaitAndLetsTheNextRequestRecover() = runTest {
        val provider = mockk<SynchronizerProvider>()
        val preference = mockk<IsTorEnabledStorageProvider>()
        val synchronizer = mockk<Synchronizer>()
        val tor = mockk<io.ktor.client.HttpClient>()
        coEvery { preference.get() } returns true
        coEvery { provider.getSynchronizer() } coAnswers { awaitCancellation() }
        val client = HttpClientProviderImpl(provider, preference)
        mockkObject(OkHttp)
        try {
            every { OkHttp.create(any()) } throws AssertionError("Unexpected direct connection")
            withTimeout(121_000L) {
                assertFailsWith<IOException> { client.create() }
            }
            coEvery { provider.getSynchronizer() } returns synchronizer
            coEvery { synchronizer.getTorHttpClient(any()) } returns tor
            assertEquals(tor, client.create())
            coVerify(exactly = 2) { provider.getSynchronizer() }
            verify(exactly = 0) { OkHttp.create(any()) }
        } finally {
            unmockkObject(OkHttp)
        }
    }

    @Test
    fun modeChangeStopsPendingAndNewTorLookups() = runTest {
        val gate = WalletSdkTransportGate()
        val generation = MutableStateFlow(0L)
        val suppressed = MutableStateFlow(false)
        val wallet = MutableStateFlow(WalletSdkRead(0L, null))
        backgroundScope.launch {
            gate.walletInput(gate.walletDecisions(wallet, generation, suppressed), generation, suppressed).collect {}
        }
        backgroundScope.launch { gate.transportInput({ flowOf(false) }, generation, suppressed).collect {} }
        testScheduler.runCurrent()
        val provider = mockk<SynchronizerProvider>()
        coEvery { provider.getSynchronizer() } coAnswers { awaitCancellation() }
        val client = HttpClientProviderImpl(provider, mockk(), gate)
        val waiting = async { assertFailsWith<IllegalStateException> { client.createTor() } }
        testScheduler.runCurrent()
        gate.saveMode(true) {}
        waiting.await()
        assertFailsWith<IllegalStateException> { client.createTor() }
        coVerify(exactly = 1) { provider.getSynchronizer() }
    }

    @Test
    fun cancelledTorWriteUsesConditionalRollbackStorage() = runTest {
        val storage = mockk<PreferenceProvider>()
        val preferences = mockk<EncryptedPreferenceProvider>()
        coEvery { preferences() } returns storage
        val key = PreferenceKey("is_tor_Enabled")
        coEvery { storage.putStringWithRollbackIfAllowed(key, "true", any()) } coAnswers {
            thirdArg<() -> Boolean>()()
        }
        val setting = IsTorEnabledStorageProviderImpl(preferences)
        assertTrue(!setting.storeIfAllowed(true) { false })
        coVerify(exactly = 1) { storage.putStringWithRollbackIfAllowed(key, "true", any()) }
    }

    @Test
    fun unavailableTorClientStopsSwapApiWithoutDirectFallback() =
        runTest {
            val failure = IOException("Isolated Tor client unavailable")
            val synchronizer = mockk<Synchronizer>()
            val synchronizerProvider = mockk<SynchronizerProvider>()
            coEvery { synchronizerProvider.getSynchronizer() } returns synchronizer
            coEvery { synchronizer.getTorHttpClient(any()) } throws failure
            assertTorFailure(synchronizerProvider, failure)
        }

    @Test
    fun unavailableSynchronizerStopsSwapApiWithoutDirectFallback() =
        runTest {
            val failure = IOException("Isolated synchronizer unavailable")
            val synchronizerProvider = mockk<SynchronizerProvider>()
            coEvery { synchronizerProvider.getSynchronizer() } throws failure
            assertTorFailure(synchronizerProvider, failure)
        }

    @Test
    fun unreadableStoredTorValueDoesNotBecomeADirectRoute() = runTest {
        val torKey = PreferenceKey("is_tor_Enabled")
        val preferenceStore = mockk<PreferenceProvider>()
        val preferences = mockk<EncryptedPreferenceProvider>()
        coEvery { preferences() } returns preferenceStore
        coEvery { preferenceStore.getString(torKey) } throws SecurityException("Test setting unavailable")
        val preference = IsTorEnabledStorageProviderImpl(preferences)
        val synchronizerProvider = mockk<SynchronizerProvider>()
        val client = HttpClientProviderImpl(synchronizerProvider, preference)

        mockkObject(OkHttp)
        try {
            every { OkHttp.create(any()) } throws AssertionError("Direct HTTP engine is forbidden in this test")
            assertFailsWith<SecurityException> { client.create() }
            verify(exactly = 0) { OkHttp.create(any()) }
            coVerify(exactly = 0) { synchronizerProvider.getSynchronizer() }

            coEvery { preferenceStore.getString(torKey) } returns null
            assertEquals(null, preference.get())
            coEvery { preferenceStore.getString(torKey) } returns "false"
            assertEquals(false, preference.get())
            coEvery { preferenceStore.getString(torKey) } returns "true"
            assertEquals(true, preference.get())
        } finally {
            unmockkObject(OkHttp)
        }
    }

    private suspend fun assertTorFailure(
        synchronizerProvider: SynchronizerProvider,
        failure: IOException,
    ) {
        val preference = mockk<IsTorEnabledStorageProvider>()
        coEvery { preference.get() } returns true
        mockkObject(OkHttp)
        try {
            every { OkHttp.create(any()) } throws AssertionError("Direct HTTP engine is forbidden in this test")
            val api = KtorNearApiProvider(HttpClientProviderImpl(synchronizerProvider, preference))
            val requests = listOf<suspend () -> Unit>(
                { api.getSupportedTokens() },
                { api.requestQuote(mockk()) },
                { api.checkSwapStatus("isolated-unfunded-reference") },
                { api.submitDepositTransaction(mockk()) }
            )
            for (request in requests) {
                val actual = assertFailsWith<IOException> { request() }
                assertEquals(failure.message, actual.message)
                // Coroutine stack recovery may copy the exception but retains its cause.
                assertTrue(generateSequence<Throwable>(actual) { it.cause }.any { it === failure })
            }
            verify(exactly = 0) { OkHttp.create(any()) }
        } finally {
            unmockkObject(OkHttp)
        }
    }
}
