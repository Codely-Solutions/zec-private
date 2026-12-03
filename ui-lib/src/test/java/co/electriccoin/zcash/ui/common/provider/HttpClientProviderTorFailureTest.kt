package co.electriccoin.zcash.ui.common.provider

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.global.DirectHttpTransportUnavailable
import co.electriccoin.zcash.global.WalletSdkTransportGate
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.usecase.IsTorEnabledUseCase
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respondOk
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.ServerResponseException
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetAddress
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A selected Tor failure must reach the caller without constructing a direct HTTP engine. */
class HttpClientProviderTorFailureTest {
    @Test
    fun aGuardedDirectStatusRequestMakesOnlyOneAttemptAfterAServerError() = runBlocking {
        val preference = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns false }
        val clients = HttpClientProviderImpl(mockk(), preference)
        MockWebServer().use { server ->
            server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
            server.enqueue(MockResponse(code = 503))
            val url = server.url("/v0/status?depositAddress=synthetic-reference").toString()

            withContext(SwapRequestAdmission { true }) {
                clients.create().use { client ->
                    assertFailsWith<ServerResponseException> { client.get(url) }
                }
            }
            assertEquals(1, server.requestCount)

            val active = AtomicBoolean(true)
            withContext(SwapRequestAdmission(canSend = active::get)) {
                clients.create().use { client ->
                    active.set(false)
                    assertFailsWith<IOException> { client.get(url) }
                }
            }
            assertEquals(1, server.requestCount)

            server.enqueue(MockResponse.Builder().code(503).addHeader("Retry-After", "0").build())
            server.enqueue(MockResponse(code = 200))
            withContext(SwapRequestAdmission { true }) {
                clients.create().use { client ->
                    val refused = assertFailsWith<IOException> { client.get(url) }
                    assertEquals("Swap request admission is closed", refused.message)
                }
            }
            assertEquals(2, server.requestCount)
        }
    }

    @Test
    fun ownedQuoteAndDepositNotificationRetryOnlyWhileAdmitted() = runBlocking {
        val preference = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns false }
        val clients = HttpClientProviderImpl(mockk(), preference)
        val parent = checkNotNull(coroutineContext[kotlinx.coroutines.Job])
        val cases = listOf(false to false, false to true, true to false, true to true)
        for ((isQuote, revokedAfterFirstPost) in cases) {
            val owned = AtomicBoolean(true)
            val attempts = AtomicInteger()
            val wallet = WalletWriteAccess()
            val owner = SwapDepositNotificationOwner(wallet, wallet.token())
            MockWebServer().use { server ->
                server.dispatcher = object : Dispatcher() {
                    override fun dispatch(request: RecordedRequest): MockResponse {
                        if (attempts.incrementAndGet() > 1) return MockResponse(code = 200)
                        if (revokedAfterFirstPost) owned.set(false)
                        return MockResponse(code = 503)
                    }
                }
                server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
                val path = if (isQuote) "/v0/quote" else "/v0/deposit/submit"
                val url = server.url(path).toString()
                val admission = if (isQuote) SwapRequestAdmission(quoteParent = parent, canSend = owned::get)
                else SwapRequestAdmission(depositOwner = owner, canSend = owned::get)
                withContext(admission) {
                    clients.create().use { client ->
                        val submit: suspend () -> Int = {
                            client.post(url) { setBody("synthetic-reference") }.status.value
                        }
                        if (revokedAfterFirstPost) assertFailsWith<ServerResponseException> { submit() }
                        else assertEquals(200, submit())
                    }
                }
                assertEquals(if (revokedAfterFirstPost) 1 else 2, server.requestCount)
            }
        }
    }

    @Test
    fun changingToTorAfterDirectAdmissionKeepsTheStatusReferenceOffTheWire() = runBlocking {
        val transport = WalletSdkTransportGate()
        val preference = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns false }
        val clients = HttpClientProviderImpl(mockk(), preference, transport)
        val checks = AtomicInteger()
        MockWebServer().use { server ->
            server.start(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)), 0)
            server.enqueue(MockResponse(code = 200))
            val url = server.url("/v0/status?depositAddress=synthetic-reference").toString()
            withContext(SwapRequestAdmission {
                if (checks.incrementAndGet() == 2) transport.recordCommittedMode(true)
                true
            }) {
                clients.create().use { client ->
                    assertFailsWith<DirectHttpTransportUnavailable> { client.get(url) }
                }
            }
            assertEquals(2, checks.get())
            assertEquals(0, server.requestCount)
        }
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
    fun genericTorClientChecksTransportAgainBeforeEachSend() = runTest {
        val transport = WalletSdkTransportGate()
        val requests = AtomicInteger()
        val synchronizer = mockk<Synchronizer> {
            coEvery { getTorHttpClient(any()) } coAnswers {
                val configure = firstArg<HttpClientConfig<*>.() -> Unit>()
                HttpClient(MockEngine {
                    requests.incrementAndGet()
                    respondOk("{}")
                }, configure)
            }
        }
        val provider = mockk<SynchronizerProvider> { coEvery { getSynchronizer() } returns synchronizer }
        val preference = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns true }
        HttpClientProviderImpl(provider, preference, transport).create().use { client ->
            assertEquals(200, client.get("https://market.fixture.invalid/public/first").status.value)
            transport.whileSavingChoice {
                assertFailsWith<IllegalStateException> { client.get("https://market.fixture.invalid/public/second") }
            }
            transport.whileRecoveringSeed {
                assertFailsWith<IllegalStateException> { client.get("https://market.fixture.invalid/public/second") }
            }
            assertEquals(1, requests.get())
            assertEquals(200, client.get("https://market.fixture.invalid/public/second").status.value)
            assertEquals(2, requests.get())
        }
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
    fun malformedTorPreferenceCannotCreateAnyHttpClientOrDisplayOff() = runTest {
        val key = PreferenceKey("is_tor_Enabled")
        var stored: String? = "synthetic invalid preference"
        val preferences = mockk<PreferenceProvider> {
            coEvery { getString(key) } coAnswers { stored }
            every { observe(key) } returns flowOf(null)
        }
        val holder = mockk<EncryptedPreferenceProvider> {
            coEvery { this@mockk() } returns preferences
        }
        val preference = IsTorEnabledStorageProviderImpl(holder)
        val synchronizer = mockk<SynchronizerProvider>()
        val clients = HttpClientProviderImpl(synchronizer, preference)
        val display = IsTorEnabledUseCase(preference)

        mockkObject(OkHttp)
        try {
            every { OkHttp.create(any()) } throws AssertionError("Direct HTTP must be withheld")
            val failure = assertFailsWith<IllegalStateException> { clients.create() }
            assertEquals("Could not read the Tor protection setting", failure.message)
            assertNull(display.observe().first())
            verify(exactly = 0) { OkHttp.create(any()) }
        } finally {
            unmockkObject(OkHttp)
        }

        stored = "true"
        assertEquals(true, display.observe().first())
        stored = "false"
        assertEquals(false, display.observe().first())
        stored = null
        assertNull(preference.get())
        assertEquals(false, display.observe().first())
    }

    @Test
    fun withdrawingTheOwnerDuringTorClientCreationKeepsTheSavedReferenceLocal() = runTest {
        val active = AtomicBoolean(true)
        val requests = AtomicInteger()
        val started = CompletableDeferred<Unit>()
        val ready = CompletableDeferred<Unit>()
        val client = HttpClient(MockEngine {
            requests.incrementAndGet()
            error("A withdrawn status request must not reach the engine")
        })
        val synchronizer = mockk<Synchronizer> {
            coEvery { getTorHttpClient(any()) } coAnswers {
                started.complete(Unit)
                ready.await()
                client
            }
        }
        val provider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns synchronizer
        }
        val api = KtorNearApiProvider(HttpClientProviderImpl(provider, mockk()))

        val request = async {
            withContext(TorOnlyRequest(active::get)) {
                assertFailsWith<IllegalStateException> { api.checkSwapStatus("synthetic-saved-reference") }
            }
        }
        started.await()
        active.set(false)
        ready.complete(Unit)

        assertEquals("Swap status request is no longer active", request.await().message)
        assertEquals(0, requests.get())
    }

    @Test
    fun aTorClientChecksTheOperationAgainAtKtorSendEntry() = runTest {
        val active = AtomicBoolean(true)
        val requests = AtomicInteger()
        val synchronizer = mockk<Synchronizer> {
            coEvery { getTorHttpClient(any()) } coAnswers {
                val configure = firstArg<HttpClientConfig<*>.() -> Unit>()
                HttpClient(MockEngine {
                    requests.incrementAndGet()
                    error("A withdrawn request must not enter the engine")
                }) { configure() }
            }
        }
        val provider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns synchronizer
        }
        val preference = mockk<IsTorEnabledStorageProvider> { coEvery { get() } returns true }
        val clients = HttpClientProviderImpl(provider, preference)
        val parent = checkNotNull(coroutineContext[kotlinx.coroutines.Job])
        withContext(TorOnlyRequest(active::get)) {
            clients.create().use { client ->
                active.set(false)
                assertFailsWith<IOException> { client.get("https://example.invalid/status") }
            }
        }
        active.set(true)
        withContext(SwapRequestAdmission(quoteParent = parent, canSend = active::get)) {
            clients.create().use { client ->
                active.set(false)
                assertFailsWith<IOException> { client.post("https://example.invalid/quote") }
            }
        }
        assertEquals(0, requests.get())
    }

    @Test
    fun aTorOnlyRecoveryStatusRequestCannotFollowTheWalletToTheDirectRoute() = runTest {
        val preference = mockk<IsTorEnabledStorageProvider> {
            coEvery { get() } returns false
        }
        val synchronizer = mockk<Synchronizer> {
            coEvery { getTorHttpClient(any()) } throws IOException("Synthetic Tor route unavailable")
        }
        val provider = mockk<SynchronizerProvider> {
            coEvery { getSynchronizer() } returns synchronizer
        }
        val api = KtorNearApiProvider(HttpClientProviderImpl(provider, preference))
        mockkObject(OkHttp)
        try {
            every { OkHttp.create(any()) } throws AssertionError("A recovery status request must stay over Tor")
            withContext(TorOnlyRequest()) {
                assertFailsWith<IOException> { api.checkSwapStatus("isolated-unfunded-reference") }
            }
            verify(exactly = 0) { OkHttp.create(any()) }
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
            val wallet = WalletWriteAccess()
            val owner = SwapDepositNotificationOwner(wallet, wallet.token())
            val requests = listOf<suspend () -> Unit>(
                { api.getSupportedTokens() },
                {
                    val parent = checkNotNull(kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job])
                    withContext(SwapRequestAdmission(quoteParent = parent)) { api.requestQuote(mockk()) }
                },
                { api.checkSwapStatus("isolated-unfunded-reference") },
                {
                    withContext(SwapRequestAdmission(depositOwner = owner)) {
                        api.submitDepositTransaction(mockk())
                    }
                }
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
