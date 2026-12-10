package co.electriccoin.zcash.preference

import android.content.Context
import co.electriccoin.zcash.preference.api.PreferenceProvider

class EncryptedPreferenceProvider(
    private val context: Context
) : PreferenceHolder() {
    override suspend fun create(): PreferenceProvider =
        AndroidPreferenceProvider.newEncrypted(context, WALLET_PREFERENCES)

    suspend fun clearForWalletReset(): Boolean {
        val provider = this() as AndroidPreferenceProvider
        return provider.clearEncryptedForReset {
            context.getSharedPreferences(WALLET_PREFERENCES, Context.MODE_PRIVATE)
        }
    }

    suspend fun purgeQuarantine() = purgeEncryptedPreferencesQuarantine(quarantineDirectory(context))

    private companion object {
        const val WALLET_PREFERENCES = "co.electriccoin.zcash.encrypted"
    }
}
