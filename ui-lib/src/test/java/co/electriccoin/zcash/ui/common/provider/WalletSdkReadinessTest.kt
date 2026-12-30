package co.electriccoin.zcash.ui.common.provider

import android.content.Context
import cash.z.ecc.android.bip39.Mnemonics
import cash.z.ecc.android.sdk.WalletInitMode
import cash.z.ecc.android.sdk.model.PersistableWallet
import cash.z.ecc.android.sdk.model.SeedPhrase
import cash.z.ecc.android.sdk.model.ZcashNetwork
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.zcash.preference.AndroidPreferenceProvider
import co.electriccoin.zcash.preference.EncryptedPreferenceProvider
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.common.model.OnboardingState
import co.electriccoin.zcash.ui.common.usecase.ValidateSeedUseCase
import co.electriccoin.zcash.ui.preference.StandardPreferenceKeys
import co.electriccoin.zcash.ui.screen.walletbackup.recoveryText
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WalletSdkReadinessTest {
    private val wallet = PersistableWallet(
        network = ZcashNetwork.Mainnet,
        endpoint = LightWalletEndpoint("fixture.invalid", 443, true),
        birthday = null,
        seedPhrase = SeedPhrase(List(SeedPhrase.SEED_PHRASE_SIZE) { "abandon" }),
        walletInitMode = WalletInitMode.NewWallet,
    )

    @Test
    fun storedSeedCannotOpenTheEngineUntilReadyCommits() = runTest {
        val fixture = fixture("commit")
        val walletProvider = fixture.provider()
        val observed = mutableListOf<PersistableWallet?>()
        backgroundScope.launch { walletProvider.sdkWallet.collect { observed += it } }
        walletProvider.store(wallet)
        assertEquals(wallet.seedPhrase, walletProvider.getPersistableWallet()?.seedPhrase)
        runCurrent()
        assertEquals(listOf<PersistableWallet?>(null), observed)

        fixture.writeAccess.commitOnboarding {
            fixture.setOnboarding(OnboardingState.READY.toNumber().toString())
            runCurrent()
            assertEquals(listOf<PersistableWallet?>(null), observed)
        }
        runCurrent()
        assertEquals(listOf(null, wallet), observed)
    }

    @Test
    fun unacknowledgedReadyCannotPublishEvenIfItReachedThePreferenceCache() = runTest {
        val fixture = fixture("retry")
        val walletProvider = fixture.provider()
        walletProvider.store(wallet)

        assertFailsWith<IllegalStateException> {
            fixture.writeAccess.commitOnboarding {
                fixture.setOnboarding(OnboardingState.READY.toNumber().toString())
                error("synthetic write acknowledgement failure")
            }
        }
        assertNull(walletProvider.sdkWallet.first())

        fixture.writeAccess.commitOnboarding { fixture.setOnboarding(OnboardingState.READY.toNumber().toString()) }
        assertEquals(wallet, walletProvider.sdkWallet.first())
    }

    @Test
    fun coldStartReplaysProvisioningAndRetirementKeepsTheLiveEngineInput() = runTest {
        val fixture = fixture("cold")
        fixture.provider().store(wallet)
        fixture.setOnboarding("invalid")
        val reopened = fixture.provider()
        assertNull(reopened.sdkWallet.first())

        fixture.setOnboarding(OnboardingState.READY.toNumber().toString())
        val observed = mutableListOf<PersistableWallet?>()
        backgroundScope.launch { reopened.sdkWallet.collect { observed += it } }
        runCurrent()
        assertEquals(listOf<PersistableWallet?>(wallet), observed)

        reopened.markProvisioned(wallet, reopened.writeVersion) { false }
        assertEquals(WalletInitMode.NewWallet, fixture.provider().sdkWallet.first()?.walletInitMode)
        reopened.markProvisioned(wallet, reopened.writeVersion) { true }
        runCurrent()
        assertEquals(listOf<PersistableWallet?>(wallet), observed)
        assertEquals(WalletInitMode.ExistingWallet, fixture.provider().sdkWallet.first()?.walletInitMode)
        assertEquals(WalletInitMode.NewWallet, fixture.provider().getSetupMode())
        val newEndpoint = LightWalletEndpoint("replacement.invalid", 443, true)
        val replacement = wallet.copy(endpoint = newEndpoint)
        assertTrue(reopened.storeIfCurrent(wallet, replacement, reopened.writeVersion))
        val updated = fixture.provider().sdkWallet.first()
        assertEquals(newEndpoint, updated?.endpoint)
        assertEquals(WalletInitMode.ExistingWallet, updated?.walletInitMode)
    }

    @Test
    fun endpointWriteRejectsAReplacedGenerationEvenWithIdenticalWalletData() = runTest {
        val fixture = fixture("stale-endpoint")
        val provider = fixture.provider()
        provider.store(wallet)
        val version = provider.writeVersion
        val expected = requireNotNull(provider.getPersistableWallet())
        fixture.writeAccess.replaceWallet { }
        val replacement = expected.copy(endpoint = LightWalletEndpoint("stale.invalid", 443, true))

        assertFalse(provider.storeIfCurrent(expected, replacement, version))
        assertEquals(expected.endpoint, provider.getPersistableWallet()?.endpoint)
    }

    @Test
    fun manualPinOfCurrentEndpointVetoesPendingSwitchAndRejectedSelectionKeepsBothValues() = runTest {
        val fixture = fixture("manual-pin")
        val provider = fixture.provider()
        provider.store(wallet)
        val version = provider.writeVersion
        val selected = requireNotNull(provider.getPersistableWallet())
        val replacement = selected.copy(endpoint = LightWalletEndpoint("auto.invalid", 443, true))

        assertTrue(provider.storeIfCurrent(selected, selected, version, EndpointChange.MANUAL))
        assertEquals(false, fixture.mode.get())
        assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.SWITCH))
        assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.AUTOMATIC) { false })
        assertEquals(selected.endpoint, provider.getPersistableWallet()?.endpoint)
        assertEquals(false, fixture.mode.get())

        assertTrue(provider.storeIfCurrent(selected, replacement, version, EndpointChange.AUTOMATIC))
        assertEquals(replacement.endpoint, provider.getPersistableWallet()?.endpoint)
        assertEquals(true, fixture.mode.get())
        assertFalse(provider.storeIfCurrent(replacement, selected, version, EndpointChange.SWITCH) { false })
        assertEquals(replacement.endpoint, provider.getPersistableWallet()?.endpoint)
    }

    @Test
    fun endpointSelectionWaitsForHeldGiftsToClose() = runTest {
        var released = false
        val transport = WalletTransportAccess(permitsEndpointChange = { released })
        val provider = fixture("gift-route", transport).provider()
        provider.store(wallet)
        val selected = requireNotNull(provider.getPersistableWallet())
        val replacement = selected.copy(endpoint = LightWalletEndpoint("other.invalid", 443, true))
        val version = provider.writeVersion
        assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.MANUAL))
        assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.SWITCH))
        released = true
        assertTrue(provider.storeIfCurrent(selected, replacement, version, EndpointChange.MANUAL))
    }

    @Test
    fun waitingEndpointWriteDoesNotBlockAdmittedNoteSplit() = runTest {
        val fixture = fixture("split-admission")
        val provider = fixture.provider()
        provider.store(wallet)
        val selected = requireNotNull(provider.getPersistableWallet())
        val replacement = selected.copy(endpoint = LightWalletEndpoint("other.invalid", 443, true))
        val version = provider.writeVersion
        val switch = fixture.writeAccess.write(version) {
            val waiting = async(start = CoroutineStart.UNDISPATCHED) {
                provider.storeIfCurrent(selected, replacement, version, EndpointChange.SWITCH)
            }
            assertFalse(waiting.isCompleted)
            withTimeout(1_000) {
                provider.onMigrationRoute(selected.endpoint, provider.readGeneration.value) { Unit }
            }
            waiting
        }
        assertTrue(requireNotNull(switch).await())
    }

    @Test
    fun refusedRelayStopsMigrationBeforeSdkSubmission() = runTest {
        val provider = fixture("migration-unavailable").provider()
        val refused = LightWalletEndpoint("ohttp.zec-private.invalid", 443, true)
        val failure = assertFailsWith<IllegalStateException> {
            provider.onMigrationRoute(refused, provider.readGeneration.value) { error("Unexpected submission") }
        }
        assertEquals("Migration route unavailable", failure.message)
    }

    @Test
    fun migrationChecksTheRouteAgainOnEveryRetry() = runTest {
        val provider = fixture("migration-retry").provider()
        provider.store(wallet)
        val selected = requireNotNull(provider.getPersistableWallet())
        val replacement = selected.copy(endpoint = LightWalletEndpoint("other.invalid", 443, true))
        val generation = provider.readGeneration.value
        val version = provider.writeVersion
        suspend fun switch() = provider.storeIfCurrent(selected, replacement, version, EndpointChange.MANUAL)
        provider.onMigrationRoute(selected.endpoint, generation) { assertFalse(switch()) }
        assertTrue(switch())
        var sent = false
        assertFailsWith<IllegalStateException> {
            provider.onMigrationRoute(selected.endpoint, generation) { sent = true }
        }
        assertFalse(sent)
    }

    @Test
    fun endpointChangesWaitForAdmittedSubmissionWorkersToDrain() = runTest {
        val transport = WalletTransportAccess()
        val fixture = fixture("endpoint-drain", transport)
        val provider = fixture.provider()
        provider.store(wallet)
        val version = provider.writeVersion
        val selected = requireNotNull(provider.getPersistableWallet())
        val replacement = selected.copy(endpoint = LightWalletEndpoint("other.invalid", 443, true))
        val releaseWorker = transport.whileOperating { lease ->
            assertFalse(provider.storeIfCurrent(selected, selected, version, EndpointChange.MANUAL))
            lease.retainUntilDrain()
        }
        try {
            assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.SWITCH))
            assertFalse(provider.storeIfCurrent(selected, replacement, version, EndpointChange.AUTOMATIC))
            assertEquals(selected.endpoint, provider.getPersistableWallet()?.endpoint)
            assertNull(fixture.mode.get())
        } finally {
            releaseWorker()
        }
        assertTrue(provider.storeIfCurrent(selected, replacement, version, EndpointChange.MANUAL))
    }

    @Test
    fun reopenedRestoreKeepsAllWordsAndMasksEachUntilRevealed() = runTest {
        for (size in listOf(12, 18, 24)) {
            val fixture = fixture("restore-words-$size")
            val words = Mnemonics.MnemonicCode(ByteArray(size * 4 / 3)).words.map { it.concatToString() }
            val seed = requireNotNull(ValidateSeedUseCase()(words))
            val restore = wallet.copy(seedPhrase = seed, walletInitMode = WalletInitMode.RestoreWallet)
            fixture.provider().storeRestore(restore, false)
            fixture.setOnboarding(OnboardingState.READY.toNumber().toString())
            val reopened = requireNotNull(fixture.provider().sdkWallet.first()).seedPhrase.split
            assertTrue(reopened == words)
            assertTrue(recoveryText(reopened, false) == List(size) { "*" }.joinToString(" "))
            assertTrue(recoveryText(reopened, true) == words.joinToString(" "))
        }
    }

    @Test
    fun restoreCommitsExplicitTorChoiceWithItsWallet() = runTest {
        for (enabled in listOf(true, false)) {
            val fixture = fixture("restore-tor-$enabled")
            fixture.tor.store(!enabled)
            fixture.provider().storeRestore(wallet.copy(walletInitMode = WalletInitMode.RestoreWallet), enabled)
            assertEquals(enabled, fixture.tor.get())
            fixture.setOnboarding(OnboardingState.READY.toNumber().toString())
            assertEquals(enabled, fixture.provider().sdkWalletReads.first { it.wallet != null }.expectedTor)
            assertEquals(WalletInitMode.RestoreWallet, fixture.provider().getSetupMode())
        }
    }

    private fun TestScope.fixture(name: String, transport: WalletTransportAccess = WalletTransportAccess()): Fixture {
        val context = RuntimeEnvironment.getApplication()
        val dispatcher = StandardTestDispatcher(testScheduler)
        val encrypted = AndroidPreferenceProvider(
            context.getSharedPreferences("$name-wallet", Context.MODE_PRIVATE), dispatcher,
        )
        val standard = AndroidPreferenceProvider(
            context.getSharedPreferences("$name-app", Context.MODE_PRIVATE), dispatcher,
        )
        val encryptedHolder = mockk<EncryptedPreferenceProvider> { coEvery { this@mockk() } returns encrypted }
        val standardHolder = mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns standard }
        val access = WalletWriteAccess()
        return Fixture(
            access,
            IsServerSelectionAutomaticProviderImpl(encryptedHolder),
            IsTorEnabledStorageProviderImpl(encryptedHolder),
            {
                PersistableWalletProviderImpl(
                    encryptedHolder, access, standardPreferences = standardHolder, transport = transport,
                )
            },
        ) { value -> standard.putString(StandardPreferenceKeys.ONBOARDING_STATE.key, value) }
    }

    private class Fixture(
        val writeAccess: WalletWriteAccess,
        val mode: IsServerSelectionAutomaticProvider,
        val tor: IsTorEnabledStorageProvider,
        val provider: () -> PersistableWalletProviderImpl,
        val setOnboarding: suspend (String) -> Unit,
    )
}
