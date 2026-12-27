package co.electriccoin.zcash.ui.common.datasource

import cash.z.ecc.android.sdk.model.AccountUuid
import co.electriccoin.zcash.ui.common.model.WalletAccount
import co.electriccoin.zcash.ui.common.provider.ApplicationStateProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update

interface MessageAvailabilityDataSource {
    val canShowMessage: Flow<Boolean>
    fun canShowShieldMessage(owner: AccountUuid): Flow<Boolean>

    fun onMessageShown()

    fun onShieldingInitiated(account: WalletAccount)
}

class MessageAvailabilityDataSourceImpl(
    applicationStateProvider: ApplicationStateProvider,
) : MessageAvailabilityDataSource {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    private val state =
        MutableStateFlow(
            MessageAvailabilityData(
                isAppInForeground = true,
                hasMessageBeenShown = false,
                shieldingAccounts = emptySet()
            )
        )

    override val canShowMessage: Flow<Boolean> = state.map { it.canShowMessage }.distinctUntilChanged()
    override fun canShowShieldMessage(owner: AccountUuid): Flow<Boolean> =
        state.map { owner !in it.shieldingAccounts }.distinctUntilChanged()

    init {
        applicationStateProvider.isInForeground
            .onEach { isInForeground ->
                if (isInForeground) {
                    state.update {
                        it.copy(
                            isAppInForeground = true,
                            hasMessageBeenShown = false,
                            shieldingAccounts = emptySet()
                        )
                    }
                } else {
                    state.update {
                        it.copy(
                            isAppInForeground = false,
                        )
                    }
                }
            }.launchIn(scope)
    }

    override fun onMessageShown() {
        state.update { it.copy(hasMessageBeenShown = true) }
    }

    override fun onShieldingInitiated(account: WalletAccount) {
        val owner = account.sdkAccount.accountUuid
        state.update { it.copy(shieldingAccounts = it.shieldingAccounts + owner) }
    }
}

private data class MessageAvailabilityData(
    val isAppInForeground: Boolean,
    val shieldingAccounts: Set<AccountUuid>,
    val hasMessageBeenShown: Boolean,
) {
    val canShowMessage = isAppInForeground && !hasMessageBeenShown
}
