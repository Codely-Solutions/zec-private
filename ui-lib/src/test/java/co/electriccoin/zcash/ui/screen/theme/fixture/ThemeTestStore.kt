package co.electriccoin.zcash.ui.screen.theme.fixture

import androidx.navigation.NavBackStackEntry
import co.electriccoin.zcash.preference.StandardPreferenceProvider
import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.BaseNavigationCommand
import co.electriccoin.zcash.ui.NavigationCommand
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.provider.AppearanceModeStorageProvider
import co.electriccoin.zcash.ui.common.provider.IsOledEnabledStorageProvider
import co.electriccoin.zcash.ui.common.usecase.SetAppearanceModeUseCase
import co.electriccoin.zcash.ui.common.usecase.ShowErrorUseCase
import co.electriccoin.zcash.ui.design.theme.AppearanceMode
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlin.reflect.KClass

internal fun themeSave(
    router: NavigationRouter,
    mode: AppearanceModeStorageProvider,
    oled: IsOledEnabledStorageProvider,
    showError: ShowErrorUseCase = mockk(),
    beforeCommit: suspend () -> Unit = {},
): SetAppearanceModeUseCase {
    val store = mockk<PreferenceProvider>()
    coEvery { store.putStringsWithRollbackIfAllowed(any(), any()) } coAnswers {
        val values = firstArg<Map<PreferenceKey, String?>>()
        val selected = AppearanceMode.valueOf(requireNotNull(values[PreferenceKey("appearance_mode")]))
        val black = requireNotNull(values[PreferenceKey("is_oled_enabled")]).toBooleanStrict()
        beforeCommit()
        val allowed = secondArg<() -> Boolean>()()
        if (allowed) {
            mode.store(selected)
            oled.store(black)
        }
        allowed
    }
    return SetAppearanceModeUseCase(
        router,
        mockk<StandardPreferenceProvider> { coEvery { this@mockk() } returns store },
        showError,
    )
}

internal class FakeAppearanceModeStorageProvider(
    stored: AppearanceMode?
) : AppearanceModeStorageProvider {
    private val state = MutableStateFlow(stored)

    val stored: AppearanceMode?
        get() = state.value

    override suspend fun get(): AppearanceMode? = state.value

    override suspend fun store(amount: AppearanceMode) {
        state.value = amount
    }

    override fun observe(): Flow<AppearanceMode?> = state

    override suspend fun clear() {
        state.value = null
    }
}

internal class FakeIsOledEnabledStorageProvider(
    stored: Boolean?
) : IsOledEnabledStorageProvider {
    private val state = MutableStateFlow(stored)

    val stored: Boolean?
        get() = state.value

    override suspend fun get(): Boolean? = state.value

    override suspend fun store(amount: Boolean) {
        state.value = amount
    }

    override fun observe(): Flow<Boolean?> = state

    override suspend fun clear() {
        state.value = null
    }
}

internal class FakeNavigationRouter : NavigationRouter {
    var backCount = 0
        private set
    var backToRoute: KClass<*>? = null
        private set
    val forwardedRoutes = mutableListOf<Any>()

    override fun forward(vararg routes: Any) {
        forwardedRoutes.addAll(routes)
    }

    override fun replace(vararg routes: Any) = Unit

    override fun replaceAll(vararg routes: Any) = Unit

    override fun replaceFrom(route: KClass<*>, vararg routes: Any) = Unit

    override fun back() {
        backCount++
    }

    override fun backTo(route: KClass<*>) {
        backToRoute = route
    }

    override fun custom(block: (NavBackStackEntry?) -> NavigationCommand?) = Unit

    override fun backToRoot() = Unit

    override fun observePipeline(): Flow<BaseNavigationCommand> = emptyFlow()
}
