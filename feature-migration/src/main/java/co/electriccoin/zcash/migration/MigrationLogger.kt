package co.electriccoin.zcash.migration

/** Debug events only. Keep account IDs, transfer details and exception payloads out of Logcat. */
internal fun migrationLog(message: String) {
    if (BuildConfig.DEBUG) android.util.Log.d("MIGRATION", message)
}
