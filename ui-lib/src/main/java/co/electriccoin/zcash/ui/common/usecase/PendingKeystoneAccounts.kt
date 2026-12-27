package co.electriccoin.zcash.ui.common.usecase

import com.keystone.module.ZcashAccounts
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/** The scanned accounts contain viewing keys. Only a random reference may enter navigation state. */
class PendingKeystoneAccounts {
    private class Scan(val accounts: ZcashAccounts, val id: String = UUID.randomUUID().toString())

    private val pending = AtomicReference<Scan?>()

    fun begin(accounts: ZcashAccounts): String = Scan(accounts).also { pending.set(it) }.id

    fun get(id: String): ZcashAccounts? = pending.get()?.takeIf { it.id == id }?.accounts

    fun clear(id: String): Boolean {
        val scan = pending.get() ?: return false
        return scan.id == id && pending.compareAndSet(scan, null)
    }
}
