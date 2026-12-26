package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.ledger.LedgerAccountPairing
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the pairing a Ledger just produced while the user answers the birthday question, and
 * nothing longer. In memory only: the pairing carries a viewing key, and the enrollment screens
 * that read it fall back to the wallet root when process death empties it.
 */
interface LedgerPairingRepository {
    fun set(pairing: LedgerAccountPairing)

    fun get(): LedgerAccountPairing?

    fun clear()

    fun clearIfCurrent(pairing: LedgerAccountPairing): Boolean
}

class LedgerPairingRepositoryImpl : LedgerPairingRepository {
    private val pending = AtomicReference<LedgerAccountPairing?>()

    override fun set(pairing: LedgerAccountPairing) = pending.set(pairing)

    override fun get(): LedgerAccountPairing? = pending.get()

    override fun clear() = pending.set(null)

    override fun clearIfCurrent(pairing: LedgerAccountPairing) = pending.compareAndSet(pairing, null)
}
