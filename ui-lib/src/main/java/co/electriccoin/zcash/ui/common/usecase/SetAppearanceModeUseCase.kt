package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.APPEARANCE_MODE
import co.electriccoin.zcash.ui.common.provider.OLED_ENABLED
import co.electriccoin.zcash.ui.common.provider.runCatchingWhileActive
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import co.electriccoin.zcash.ui.design.util.stringRes
import co.electriccoin.zcash.ui.screen.more.MoreArgs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive

class SetAppearanceModeUseCase(
    private val navigationRouter: NavigationRouter,
    private val preferences: StandardPreferenceProvider,
    private val showError: ShowErrorUseCase,
) {
    suspend operator fun invoke(appearanceMode: AppearanceMode, isOledEnabled: Boolean) {
        val owner = currentCoroutineContext()
        val selection = mapOf(APPEARANCE_MODE to appearanceMode.name, OLED_ENABLED to isOledEnabled.toString())
        val saved = runCatchingWhileActive {
            preferences().putStringsWithRollbackIfAllowed(selection) { owner.isActive }
        }
        if (saved.getOrNull() == true) {
            navigationRouter.backTo(MoreArgs::class)
        } else {
            showError(stringRes(R.string.theme_save_failed))
        }
    }
}
