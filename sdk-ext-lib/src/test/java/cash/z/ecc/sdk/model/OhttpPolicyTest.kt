package cash.z.ecc.sdk.model

import cash.z.ecc.android.sdk.model.WalletAddress
import co.electriccoin.lightwallet.client.ExperimentalPostQuantumOhttp
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import com.zodl.appconfig.AppConfig.Ohttp as Policy
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import kotlin.test.assertNull

@OptIn(ExperimentalPostQuantumOhttp::class)
class OhttpPolicyTest {
    @get:Rule
    val folder = TemporaryFolder()

    @Test
    fun migrationDestinationIsNotARecipient() = runTest {
        assertNull(AddressType.fromWalletAddress(WalletAddress.TPQ.new("unvalidated")))
    }

    @Test
    fun mainnetPolicyRetainsRelayAndEnvelopeSettings() {
        val network = checkNotNull(WalletRelay.configuration(folder.newFolder().absolutePath).mainnet)
        // Existing SDK submit plans store this host independently of the wallet marker.
        check(network.gatewayHost == "ohttp-gateway.zodl.com")
        check(network.signingPublicKeyPq != null)
        check(network.relayUrl.split(',').size == 2)
    }

    @Test
    fun onlyAnInstalledGatewayCanReplaceTheStoredMarker() {
        val gateway = LightWalletEndpoint(Policy.GATEWAY_HOST_MAINNET, 443, true)
        val custom = LightWalletEndpoint("custom.example", 443, true)
        val marker = WalletRelay.forStorage(gateway)
        check(marker.host.endsWith(".invalid"))
        check(WalletRelay.resolveInstalled(marker, gateway) == gateway)
        check(WalletRelay.resolveInstalled(marker, null) == marker)
        check(WalletRelay.resolveInstalled(gateway, null) == marker)
        check(WalletRelay.resolveInstalled(marker, custom) == marker)
        check(WalletRelay.forStorage(custom) == custom)
        check(WalletRelay.resolveInstalled(custom, gateway) == custom)
    }

    @Test
    fun reservedHostsCannotBeSavedAsOrdinaryCustomServers() = runTest {
        val alternate = LightWalletEndpoint(Policy.GATEWAY_HOST_MAINNET.uppercase() + ".", 80, false)
        check(WalletRelay.isRelay(alternate))
        check(!WalletRelay.canValidate(alternate))
        check(WalletRelay.forStorage(alternate).host.endsWith(".invalid"))
        val custom = LightWalletEndpoint("other.invalid", 443, true)
        check(WalletRelay.canValidate(custom))
        check(WalletRelay.resolve(custom) == custom)
    }

    @Test
    fun rejectDuplicateOrUnlistedRelays() {
        val relays = Policy.RELAY_URLS_MAINNET.split(',').map { it.trim() }
        val allowed = Policy.INDEPENDENT_RELAY_URL_SHA256.split(',').map { it.trim() }.toSet()
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            WalletRelay.validateRelays(listOf(relays.first(), relays.first()), allowed)
        }
        kotlin.test.assertFailsWith<IllegalArgumentException> {
            WalletRelay.validateRelays(relays + "https://unknown.invalid", allowed)
        }
    }
}
