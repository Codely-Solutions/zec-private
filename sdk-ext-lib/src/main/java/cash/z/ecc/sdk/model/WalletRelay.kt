package cash.z.ecc.sdk.model

import cash.z.ecc.android.sdk.Ohttp
import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.lightwallet.client.ExperimentalPostQuantumOhttp
import co.electriccoin.lightwallet.client.LightWalletClient
import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import co.electriccoin.lightwallet.client.model.OhttpConfiguration
import co.electriccoin.lightwallet.client.model.OhttpEnvelopeV2Ed25519Key
import co.electriccoin.lightwallet.client.model.OhttpEnvelopeV2SlhDsaKey
import co.electriccoin.lightwallet.client.model.OhttpNetworkConfiguration
import co.electriccoin.lightwallet.client.model.OhttpPqFloor
import co.electriccoin.lightwallet.client.model.OhttpRelayWeightsMlDsaKey
import java.security.MessageDigest
import com.zodl.appconfig.AppConfig.Ohttp as Policy

/** Manual mainnet route. Never add it to the automatic benchmark or broadcast pool. */
@OptIn(ExperimentalPostQuantumOhttp::class)
object WalletRelay {
    private const val HTTPS_PORT = 443
    private val marker = LightWalletEndpoint("ohttp.zec-private.invalid", HTTPS_PORT, true)
    private val gateway = LightWalletEndpoint(Policy.GATEWAY_HOST_MAINNET, HTTPS_PORT, true)

    fun configure(directory: String) {
        Ohttp.configure(configuration(directory))
    }

    internal fun configuration(directory: String) = OhttpConfiguration(network(), null, directory)

    fun available(): LightWalletEndpoint? = gateway.takeIf { LightWalletClient.isOhttpGateway(it) }

    fun isRelay(endpoint: LightWalletEndpoint): Boolean {
        val host = endpoint.host.trimEnd('.')
        return host.equals(gateway.host, ignoreCase = true) || host.equals(marker.host, ignoreCase = true)
    }

    fun forStorage(endpoint: LightWalletEndpoint) = if (isRelay(endpoint)) marker else endpoint

    suspend fun canValidate(endpoint: LightWalletEndpoint): Boolean =
        !isRelay(endpoint) || (endpoint == gateway && resolve(endpoint) == endpoint && endpoint == available())

    // Native refusal clears SDK gateway recognition. Never hand a bare gateway to gRPC.
    suspend fun resolve(endpoint: LightWalletEndpoint): LightWalletEndpoint {
        if (!isRelay(endpoint)) return endpoint
        Synchronizer.preloadNativeLibrary()
        return resolveInstalled(endpoint, available())
    }

    internal fun resolveInstalled(endpoint: LightWalletEndpoint, active: LightWalletEndpoint?) =
        if (isRelay(endpoint)) active?.takeIf { it == gateway } ?: marker else endpoint

    internal fun validateRelays(relays: List<String>, allowed: Set<String>) {
        require(relays.distinct().size == relays.size && relays.size >= 2)
        require(relays.all { url ->
            val bytes = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            bytes.joinToString("") { "%02x".format(it) } in allowed
        })
    }

    private fun network(): OhttpNetworkConfiguration {
        check(Policy.PQ_ENABLED_MAINNET)
        val relays = Policy.RELAY_URLS_MAINNET.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        check(relays.first() == Policy.RELAY_URL_MAINNET)
        validateRelays(relays, Policy.INDEPENDENT_RELAY_URL_SHA256.split(',').map { it.trim() }.toSet())
        return OhttpNetworkConfiguration(
            gatewayHost = Policy.GATEWAY_HOST_MAINNET,
            relayUrl = relays.joinToString(","),
            keysDnsName = Policy.KEYS_DNS_NAME_MAINNET,
            signingPublicKey = Policy.SIGNING_PUBKEY_MAINNET,
            relayWeightsPublicKey = Policy.RELAY_WEIGHTS_PUBKEY_MAINNET,
            signingPublicKeyV2Ed25519 = OhttpEnvelopeV2Ed25519Key.of(Policy.SIGNING_PUBKEY_V2_ED25519_MAINNET),
            signingPublicKeyPq = OhttpEnvelopeV2SlhDsaKey.of(Policy.SIGNING_PUBKEY_PQ_MAINNET),
            signingPublicKeyV2Ed25519Next =
                Policy.SIGNING_PUBKEY_V2_ED25519_NEXT_MAINNET.ifBlank { null }?.let(OhttpEnvelopeV2Ed25519Key::of),
            signingPublicKeyPqNext =
                Policy.SIGNING_PUBKEY_PQ_NEXT_MAINNET.ifBlank { null }?.let(OhttpEnvelopeV2SlhDsaKey::of),
            minSigningGeneration = Policy.MIN_SIGNING_GENERATION_MAINNET.ifBlank { "0" }.toLong(),
            pqFloor = OhttpPqFloor.of(Policy.PQ_FLOOR_MAINNET),
            relayWeightsPublicKeyPq =
                Policy.RELAY_WEIGHTS_PUBKEY_PQ_MAINNET.ifBlank { null }?.let(OhttpRelayWeightsMlDsaKey::of)
        )
    }
}
