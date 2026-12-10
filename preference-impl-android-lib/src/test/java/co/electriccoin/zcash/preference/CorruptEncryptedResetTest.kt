package co.electriccoin.zcash.preference

import android.content.SharedPreferences
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class CorruptEncryptedResetTest {
    @Test
    fun deterministicValueCorruptionClearsOnlyWalletEntriesUsingTheLoadedKeysets() = runTest {
        val keysets = mapOf(
            "__androidx_security_crypto_encrypted_prefs_key_keyset__" to "loaded-key-keyset",
            "__androidx_security_crypto_encrypted_prefs_value_keyset__" to "loaded-value-keyset",
        )
        val entries = (keysets + mapOf("synthetic-wallet" to "bad-value", "other-wallet-data" to "other-value"))
            .toMutableMap()
        val encrypted = preferences { name, _ -> error("Reset must not read encrypted values: $name") }
        val raw = preferences { name, _ ->
            when (name) {
                "getAll" -> entries.toMap()
                "edit" -> editor(entries)
                else -> error("Unexpected raw preference operation")
            }
        }
        val provider = AndroidPreferenceProvider(encrypted, StandardTestDispatcher(testScheduler))

        assertTrue(provider.clearEncryptedForReset { raw })
        assertEquals(keysets, entries)
        assertTrue(provider.clearEncryptedForReset { raw })
        assertEquals(keysets, entries)
    }

    @Test
    fun incompleteKeysetsLeaveTheRawStoreUntouched() = runTest {
        val encrypted = preferences { name, _ -> error("Unexpected encrypted operation: $name") }
        val entries = mapOf("synthetic-wallet" to "kept-until-keysets-are-available")
        val raw = preferences { name, _ ->
            check(name == "getAll")
            entries
        }
        val provider = AndroidPreferenceProvider(encrypted, StandardTestDispatcher(testScheduler))

        assertFailsWith<IllegalStateException> { provider.clearEncryptedForReset { raw } }
    }

    private fun preferences(call: (String, Array<out Any?>?) -> Any?): SharedPreferences = Proxy.newProxyInstance(
        SharedPreferences::class.java.classLoader,
        arrayOf(SharedPreferences::class.java),
    ) { _, method, args -> call(method.name, args) } as SharedPreferences

    private fun editor(entries: MutableMap<String, String>): SharedPreferences.Editor {
        val removals = mutableSetOf<String>()
        return Proxy.newProxyInstance(
            SharedPreferences.Editor::class.java.classLoader,
            arrayOf(SharedPreferences.Editor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "remove" -> proxy.also { removals += checkNotNull(args)[0] as String }
                "commit" -> true.also { removals.forEach(entries::remove) }
                else -> error("Unexpected raw editor operation")
            }
        } as SharedPreferences.Editor
    }
}
