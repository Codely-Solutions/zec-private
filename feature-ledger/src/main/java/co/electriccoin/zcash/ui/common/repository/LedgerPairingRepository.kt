package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the pairing a Ledger just produced while the user answers the birthday question, and
 * nothing longer. In memory only: the pairing carries a viewing key, and the enrollment screens
 * that read it fall back to the wallet root when process death empties it.
 */
interface LedgerPairingRepository {
    fun set(pairing: LedgerAccountPairing): String

    fun get(id: String): LedgerAccountPairing?

    fun clear()

    fun clearIfCurrent(id: String): Boolean
}

class LedgerPairingRepositoryImpl : LedgerPairingRepository {
    private class Pending(val pairing: LedgerAccountPairing, val id: String = java.util.UUID.randomUUID().toString())

    private val pending = AtomicReference<Pending?>()

    override fun set(pairing: LedgerAccountPairing) = Pending(pairing).also { pending.set(it) }.id

    override fun get(id: String) = pending.get()?.takeIf { it.id == id }?.pairing

    internal val pendingId: String? get() = pending.get()?.id

    override fun clear() = pending.set(null)

    override fun clearIfCurrent(id: String): Boolean {
        val current = pending.get() ?: return false
        return current.id == id && pending.compareAndSet(current, null)
    }
}
