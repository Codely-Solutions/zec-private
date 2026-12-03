package co.electriccoin.zcash.ui.preference

import co.electriccoin.zcash.preference.api.PreferenceProvider
import co.electriccoin.zcash.preference.model.entry.BooleanPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.IntegerPreferenceDefault
import co.electriccoin.zcash.preference.model.entry.PreferenceKey
import co.electriccoin.zcash.ui.common.model.OnboardingState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

object StandardPreferenceKeys {
    /**
     * State defining whether the user has completed any of the onboarding wallet states.
     */
    val ONBOARDING_STATE =
        IntegerPreferenceDefault(
            PreferenceKey("onboarding_state"),
            OnboardingState.NONE.toNumber()
        )

    val IS_BACKGROUND_SYNC_ENABLED = BooleanPreferenceDefault(PreferenceKey("is_background_sync_enabled"), true)

    /**
     * Screens or flows protected by required authentication
     */
    val IS_APP_ACCESS_AUTHENTICATION =
        BooleanPreferenceDefault(
            PreferenceKey("IS_APP_ACCESS_AUTHENTICATION"),
            true
        )

    val IS_HIDE_BALANCES =
        BooleanPreferenceDefault(
            PreferenceKey("IS_HIDE_BALANCES"),
            false
        )
}

/** An absent marker retains the default. Invalid stored values require wallet recovery. */
internal suspend fun PreferenceProvider.readStoredOnboardingState(): OnboardingState? {
    val raw = getString(StandardPreferenceKeys.ONBOARDING_STATE.key) ?: return OnboardingState.NONE
    return raw.toIntOrNull()?.let { OnboardingState.entries.getOrNull(it) }
}

internal fun PreferenceProvider.observeStoredOnboardingState() =
    observe(StandardPreferenceKeys.ONBOARDING_STATE.key)
        .map { readStoredOnboardingState() }
        .distinctUntilChanged()
