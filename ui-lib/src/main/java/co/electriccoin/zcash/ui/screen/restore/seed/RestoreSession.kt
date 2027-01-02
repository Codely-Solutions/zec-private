package co.electriccoin.zcash.ui.screen.restore.seed

import cash.z.ecc.android.sdk.model.SeedPhrase
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow

/** Owned by the seed entry's ViewModel. Only the random identifier crosses a navigation boundary. */
internal class RestoreSession(private val canResolve: () -> Boolean = { true }) {
    private var entry: Entry? = null

    fun start(seed: SeedPhrase): String {
        val current = entry
        if (current != null && current.seed == seed) return current.id
        return UUID.randomUUID().toString().also { entry = Entry(it, seed) }
    }

    private fun current(id: String) = entry?.takeIf { it.id == id && canResolve() }

    fun resolve(id: String): SeedPhrase? = current(id)?.seed

    fun torChoice(id: String) = current(id)?.tor

    fun clear(id: String? = null) {
        if (id == null || entry?.id == id) entry = null
    }

    private class Entry(val id: String, val seed: SeedPhrase) {
        // Editing the scan height reopens the Tor dialog within the same recovery.
        val tor = MutableStateFlow(false)
    }
}
