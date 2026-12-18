package co.electriccoin.zcash.ui.common.usecase

import cash.z.ecc.android.sdk.ext.convertZecToZatoshi
import cash.z.ecc.android.sdk.model.Zatoshi
import co.electriccoin.zcash.ui.common.datasource.AccountDataSource
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.mapNotNull
import org.zecdev.zip321.model.PaymentRequest
import java.util.UUID

class PrefillSendUseCase(
    private val accounts: AccountDataSource,
    private val access: AppAccessSession,
    private val wallet: WalletWriteAccess,
) {
    internal class Draft(val data: PrefillSendData, val job: Job, val permits: () -> Boolean)

    private val lock = Any()
    private val pending = MutableStateFlow<Map<String, Draft>>(emptyMap())

    internal fun observe(entryId: String, routeToken: String?) = pending.mapNotNull {
        synchronized(lock) {
            val entry = "entry/$entryId"
            val route = routeToken?.let { "route/$it" }
            val draft = pending.value[entry] ?: route?.let { pending.value[it] } ?: return@synchronized null
            pending.value -= listOfNotNull(entry, route).toSet()
            draft.takeIf { it.permits() }
        }
    }

    fun clear() {
        synchronized(lock) {
            pending.value.values.forEach { it.job.cancel() }
            pending.value = emptyMap()
        }
    }

    internal fun requestFromTransactionDetail(value: DetailedTransactionData): String {
        val token = UUID.randomUUID().toString()
        request(
            null, token,
            PrefillSendData.All(
                amount = value.transaction.amount,
                address = value.recipient?.address,
                fee = value.transaction.fee,
                memos = value.memos
            )
        )
        return token
    }

    internal fun request(entryId: String?, routeToken: String?, data: PrefillSendData): Job {
        require((entryId == null) != (routeToken == null))
        val key = if (entryId == null) "route/$routeToken" else "entry/$entryId"
        val job = Job()
        val grant = access.capture()
        val token = wallet.token()
        val revision = accounts.selectionRevision
        val owner = selectedId()
        val draft = Draft(data, job) {
            job.isActive && grant?.invoke() == true && wallet.permits(token) &&
                owner != null && accounts.selectionRevision == revision && selectedId() == owner
        }
        synchronized(lock) {
            val retained = pending.value.filterValues { it.permits() }.toMutableMap()
            retained.remove(key)?.job?.cancel()
            if (retained.size >= MAX_DRAFTS) retained.remove(retained.keys.first())?.job?.cancel()
            if (draft.permits()) retained[key] = draft else job.cancel()
            pending.value = retained
        }
        return job
    }

    private fun selectedId() = accounts.allAccounts.value?.singleOrNull { it.isSelected }?.sdkAccount?.accountUuid

    private companion object {
        const val MAX_DRAFTS = 8
    }
}

internal fun PaymentRequest.editableDraft(): PrefillSendData.All {
    val request = payments.single()
    return PrefillSendData.All(
        amount = request.nonNegativeAmount?.toZecValueString()?.toBigDecimal()?.convertZecToZatoshi() ?: Zatoshi(0),
        address = request.recipientAddress.value,
        fee = null,
        memos = request.memo?.data?.decodeToString()?.let { listOf(it) }
    )
}

sealed interface PrefillSendData {
    data class All(
        val amount: Zatoshi,
        val address: String?,
        val fee: Zatoshi?,
        val memos: List<String>?,
    ) : PrefillSendData

    data class FromAddressScan(
        val address: String
    ) : PrefillSendData
}
