package co.electriccoin.zcash.ui.common.component

import co.electriccoin.lightwallet.client.model.LightWalletEndpoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ZashiEndpointTextFieldParserTest {
    @Test
    fun validEndpointsRetainHostPortAndSecurityWhenReopened() {
        val onion = "zodllo6te2kegjkrqtluiucuymyrpqxrrz37afuzi6f7jcy6rxlpgzqd.onion"
        listOf(
            "https://zec.rocks:443" to LightWalletEndpoint("zec.rocks", 443, true),
            "http://mainnet.lightwalletd.com:9067" to LightWalletEndpoint("mainnet.lightwalletd.com", 9067, true),
            "grpcs://example.com:65535" to LightWalletEndpoint("example.com", 65535, true),
            "grpc://example.com:9067" to LightWalletEndpoint("example.com", 9067, false),
            "api.mainnet.lightwalletd.com:8" to LightWalletEndpoint("api.mainnet.lightwalletd.com", 8, true),
            "münchen.example:443" to LightWalletEndpoint("münchen.example", 443, true),
            "localhost:9067" to LightWalletEndpoint("localhost", 9067, true),
            "127.0.0.1:9067" to LightWalletEndpoint("127.0.0.1", 9067, true),
            "$onion:9067" to LightWalletEndpoint(onion, 9067, false)
        ).forEach { (text, endpoint) ->
            assertEquals(endpoint, ZashiEndpointTextFieldParser.toEndpointOrNull(text), text)
            val reopened = ZashiEndpointTextFieldParser.format(endpoint)
            assertEquals(endpoint, ZashiEndpointTextFieldParser.toEndpointOrNull(reopened), reopened)
        }
    }

    @Test
    fun rejectsMalformedAndAmbiguousAddresses() {
        listOf(
            "", "host", ":9067", ".host:1", "host.:1", "host..example:1",
            "host:0", "host:-1", "host:01", "host:65536", "host:9999999999", "host:abc", "host:80a",
            "host:80:80", "host:80/path", "host:80?query", "host:80#fragment", "host name:80",
            "https://host@other:443", "host%2eexample:443", "host\\other:443", "ftp://host:443"
        ).forEach { assertNull(ZashiEndpointTextFieldParser.toEndpointOrNull(it), it) }
    }
}
