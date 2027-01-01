package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.provider.IsTorEnabledStorageProvider
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

class IsTorEnabledUseCase(
    private val isTorEnabledStorageProvider: IsTorEnabledStorageProvider
) {
    internal fun observePreference(): Flow<Boolean?> = isTorEnabledStorageProvider.observe()

    fun observe(): Flow<Boolean> =
        observePreference()
            .map { it == true }
            .distinctUntilChanged()
}
