package co.electriccoin.zcash.ui.common.model

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex

/** Each reveal has its own permission within the approving app access grant. */
internal class SensitiveReveal(private val session: AppAccessSession) {
    class Permission internal constructor(internal val appGrant: AppAccessSession.Grant)

    private val current = MutableStateFlow<Permission?>(null)
    private val pending = Mutex()
    private var requestOwner = Any()

    val changes = combine(session.grant, current) { active, revealed -> revealed?.takeIf { it.appGrant === active } }

    val isRevealed: Boolean
        get() = permits(current.value)

    fun permits(permission: Permission?): Boolean =
        permission != null && session.permits(permission.appGrant) && current.value === permission

    suspend fun request(grant: AppAccessSession.Grant, canStart: () -> Boolean, approve: suspend () -> Boolean) {
        if (!pending.tryLock()) return
        try {
            val owner = requestOwner
            if (isRevealed || !canStart() || !session.permits(grant)) return
            if (approve() && session.permits(grant) && requestOwner === owner) {
                current.value = Permission(grant)
            }
        } finally {
            pending.unlock()
        }
    }

    fun hide() {
        requestOwner = Any()
        current.value = null
    }
}
