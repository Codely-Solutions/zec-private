package co.electriccoin.zcash.ui.common.model

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Retain the edit authorization across dispatcher changes and repository-owned writes. */
internal class AccountEdit(
    val version: Long,
    private val accountKeyId: String,
    private val permits: () -> Boolean,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<AccountEdit>

    fun requireCurrent(account: WalletAccount? = null) {
        if (!permits() || (account != null && account.sdkAccount.accountUuid.toStorageKeyId() != accountKeyId)) {
            throw CancellationException("Account edit expired")
        }
    }
}

internal suspend fun WalletAccount.checkAccountEdit() {
    val context = currentCoroutineContext()
    context.ensureActive()
    context[AccountEdit]?.requireCurrent(this)
}
