package co.electriccoin.zcash.ui.common.repository

import androidx.compose.ui.graphics.Color
import cash.z.ecc.android.sdk.model.Account
import cash.z.ecc.android.sdk.model.BlockHeight
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentAccess
import co.electriccoin.zcash.ui.common.provider.WalletEnrollmentToken
import co.electriccoin.zcash.ui.screen.connecthw.CommittedEnrollmentBirthday
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Holds the full viewing key, the birthday, the name and the icon colour a view-only import collected
 * until the account is imported. Memory only: the key never reaches a navigation route, saved state, preferences or a
 * log, and process death drops it, after which the flow has to start again.
 */
internal interface ViewOnlyPendingImportRepository {
    val pendingImport: Flow<PendingViewOnlyImport?>

    fun get(): PendingViewOnlyImport?

    fun set(pendingImport: PendingViewOnlyImport)

    fun clear()

    fun replace(expected: PendingViewOnlyImport, replacement: PendingViewOnlyImport?): Boolean
}

internal class ViewOnlyPendingImportRepositoryImpl(
    private val walletEnrollment: WalletEnrollmentAccess? = null,
) : ViewOnlyPendingImportRepository {
    private class StoredImport(val value: PendingViewOnlyImport)

    // Every accepted request has its own identity, including another request with equal values.
    private val pending = MutableStateFlow<StoredImport?>(null)
    override val pendingImport = (walletEnrollment?.let {
        combine(pending, it.ownershipChanges) { _, _ -> get() }
    } ?: pending.map { it?.value }).distinctUntilChanged()

    @Synchronized
    override fun get(): PendingViewOnlyImport? {
        val value = pending.value?.value ?: return null
        return if (walletEnrollment != null && value.enrollment?.let(walletEnrollment::permits) != true) {
            pending.value = null
            null
        } else {
            value
        }
    }

    @Synchronized
    override fun set(pendingImport: PendingViewOnlyImport) {
        pending.value = StoredImport(pendingImport)
    }

    @Synchronized
    override fun clear() {
        pending.value = null
    }

    @Synchronized
    override fun replace(expected: PendingViewOnlyImport, replacement: PendingViewOnlyImport?): Boolean {
        val actual = if (replacement == null) pending.value?.value else get()
        if (actual !== expected) return false
        pending.value = replacement?.let(::StoredImport)
        return true
    }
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
    val importedAccount: Account? = null,
    val enrollment: WalletEnrollmentToken? = null,
) {
    val committedBirthday: CommittedEnrollmentBirthday?
        get() = importedAccount?.let { CommittedEnrollmentBirthday(birthday, it) }

    /**
     * Overridden so the viewing key is never printed.
     */
    override fun toString() = "PendingViewOnlyImport(ufvk=***, name=$name, color=$color, birthday=$birthday)"
}
