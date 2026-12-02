package co.electriccoin.zcash.ui.common.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** Each reveal has its own permission within the approving app access grant. */
internal class SensitiveReveal(private val session: AppAccessSession) {
    class Permission internal constructor(internal val appGrant: AppAccessSession.Grant)

    private val current = MutableStateFlow<Permission?>(null)

    val changes = combine(session.grant, current) { active, revealed -> revealed?.takeIf { it.appGrant === active } }

    val isRevealed: Boolean
        get() = permits(current.value)

    fun permits(permission: Permission?): Boolean =
        permission != null && session.permits(permission.appGrant) && current.value === permission

    fun reveal(grant: AppAccessSession.Grant) {
        if (session.permits(grant)) current.value = Permission(grant)
    }

    fun hide() {
        current.value = null
    }
}
