package co.electriccoin.zcash.ui.common.repository

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.BlockHeight
import java.util.concurrent.atomic.AtomicReference

/**
 * Holds the full viewing key, the birthday, the name and the icon colour a view-only import collected
 * until the account is imported. Memory only: the key never reaches a navigation route, saved state, preferences or a
 * log, and process death drops it, after which the flow has to start again.
 */
internal interface ViewOnlyPendingImportRepository {
    fun snapshot(): ImportSnapshot

    fun get(): PendingViewOnlyImport? = snapshot().value

    fun begin(): Any

    fun end(root: Any)

    fun accept(expected: ImportSnapshot, value: PendingViewOnlyImport): String?

    fun replace(expected: PendingViewOnlyImport, replacement: PendingViewOnlyImport?): Boolean
}

internal class ImportSnapshot(
    val root: Any = Any(),
    val id: String = java.util.UUID.randomUUID().toString(),
    val value: PendingViewOnlyImport? = null,
)

internal class ViewOnlyPendingImportRepositoryImpl : ViewOnlyPendingImportRepository {
    private val pending = AtomicReference(ImportSnapshot())

    override fun snapshot(): ImportSnapshot = pending.get()

    override fun begin(): Any = ImportSnapshot().also { pending.set(it) }.root

    override fun end(root: Any) {
        pending.updateAndGet { if (it.root === root) ImportSnapshot() else it }
    }

    override fun accept(expected: ImportSnapshot, value: PendingViewOnlyImport): String? {
        val next = ImportSnapshot(expected.root, value = value)
        return next.id.takeIf { pending.compareAndSet(expected, next) }
    }

    override fun replace(expected: PendingViewOnlyImport, replacement: PendingViewOnlyImport?): Boolean {
        val current = snapshot()
        return current.value === expected &&
            pending.compareAndSet(current, ImportSnapshot(current.root, current.id, replacement))
    }

    fun set(pendingImport: PendingViewOnlyImport) {
        checkNotNull(accept(snapshot(), pendingImport))
    }

    fun clear() = end(snapshot().root)
}

/**
 * A full viewing key waiting to be imported under [name], with the icon [color] picked for it, if
 * any. [birthday] is the height the birthday screens settled on, which come before the name, and
 * null until they did.
 */
internal data class PendingViewOnlyImport(
    val ufvk: String,
    val name: String,
    val color: Color? = null,
    val birthday: BlockHeight? = null,
) {
    /**
     * Overridden so the viewing key is never printed.
     */
    override fun toString() = "PendingViewOnlyImport(ufvk=***, name=$name, color=$color, birthday=$birthday)"
}
