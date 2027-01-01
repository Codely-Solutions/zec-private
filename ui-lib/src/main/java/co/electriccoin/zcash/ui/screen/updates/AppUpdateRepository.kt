package co.electriccoin.zcash.ui.screen.updates

import android.content.Context
import co.electriccoin.zcash.spackle.getPackageInfoCompat
import co.electriccoin.zcash.spackle.versionCodeCompat
import co.electriccoin.zcash.ui.BuildConfig
import co.electriccoin.zcash.ui.common.provider.HttpClientProvider
import co.electriccoin.zcash.ui.common.provider.readBoundedBytes
import io.ktor.client.plugins.expectSuccess
import io.ktor.client.request.prepareGet
import io.ktor.client.request.header
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.IOException

sealed interface AppUpdateState {
    data object Idle : AppUpdateState
    data object Checking : AppUpdateState
    data class Current(val checkedAt: Long) : AppUpdateState
    data class Available(val release: AppUpdateRelease, val dismissed: Boolean = false) : AppUpdateState
    data object Failed : AppUpdateState
}

class AppUpdateRepository(
    context: Context,
    private val httpClientProvider: HttpClientProvider,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val appContext = context.applicationContext
    private val preferences = appContext.getSharedPreferences("app_update_discovery", Context.MODE_PRIVATE)
    private val installedCode =
        appContext.packageManager.getPackageInfoCompat(appContext.packageName, 0L).versionCodeCompat
    private val mutex = Mutex()
    private val mutableState = MutableStateFlow(cachedState())
    val state: StateFlow<AppUpdateState> = mutableState.asStateFlow()
    val enabled: Boolean =
        !BuildConfig.DEBUG && BuildConfig.FLAVOR_network == "zcashmainnet" &&
            appContext.packageName == "com.personal.zecprivate.foss"

    fun cachedNotice(): AppUpdateRelease? =
        UpdatePolicy.notice(cachedRelease(), installedCode, preferences.getInt("dismissed", 0))

    internal fun currentOffer(): AppUpdateRelease? = (cachedState() as? AppUpdateState.Available)?.release

    internal fun nextCheckDelayMillis(): Long {
        val elapsed = lastAttempt?.let { nowMillis() - it }
        return if (elapsed != null && elapsed in 0 until UPDATE_INTERVAL_MILLIS) {
            UPDATE_INTERVAL_MILLIS - elapsed
        } else {
            CHECK_BUSY_RETRY_MILLIS // An overlapping manual check or a clock change can leave automatic work due.
        }
    }

    suspend fun check(manual: Boolean = false) {
        // Drop overlapping checks rather than queueing repeated manual requests.
        if (!enabled || !mutex.tryLock()) return
        try {
            val now = nowMillis()
            val last = lastAttempt
            if (!UpdatePolicy.shouldCheck(now, last, manual)) return
            mutableState.value = AppUpdateState.Checking
            try {
                val release = readLatestRelease()
                val completedAt = nowMillis()
                preferences.edit()
                    .putString("release", encodeCache(release))
                    .putLong("release_checked_at", completedAt)
                    .putLong("last_completed_check", completedAt)
                    .remove("last_check")
                    .remove("last_check_failed")
                    .apply()
                mutableState.value = cachedState()
            } catch (_: Exception) {
                // Leaving the screen cancels the caller. An interrupted client can fail independently.
                val caller = currentCoroutineContext()
                if (!caller.isActive) {
                    mutableState.value = cachedState()
                    caller.ensureActive()
                }
                preferences.edit()
                    .putLong("last_completed_check", nowMillis())
                    .remove("last_check")
                    .putBoolean("last_check_failed", true)
                    .apply()
                mutableState.value = AppUpdateState.Failed
            }
        } finally {
            mutex.unlock()
        }
    }

    suspend fun dismiss(versionCode: Int) = mutex.withLock {
        if (currentOffer()?.versionCode != versionCode) return@withLock
        preferences.edit().putInt("dismissed", versionCode).apply()
        mutableState.value = cachedState()
    }

    /** Native client disposal can block after cancellation; keep its whole lifetime off Main. */
    suspend fun readLatestRelease(): AppUpdateRelease = withContext(Dispatchers.IO) {
        withTimeoutOrNull(REQUEST_DEADLINE_MILLIS) {
            httpClientProvider.create().use { client ->
                client.prepareGet(LATEST_RELEASE_URL) {
                    expectSuccess = false
                    header("Accept", "application/vnd.github+json")
                    header("User-Agent", "ZEC-Private")
                    header("X-GitHub-Api-Version", "2022-11-28")
                }.execute { response ->
                    require(response.status.value == HTTP_OK)
                    val bytes = response.readBoundedBytes(MAX_METADATA_BYTES)
                    UpdatePolicy.parse(bytes.decodeToString(throwOnInvalidSequence = true))
                }
            }
        } ?: throw IOException("Update check deadline exceeded")
    }

    private val lastAttempt: Long?
        get() {
            val completedAt = preferences.getLong("last_completed_check", -1L)
            if (completedAt >= 0) return completedAt
            // The old attempt timestamp was written before I/O. Only a successful result has a proven end time.
            return preferences.getLong("release_checked_at", -1L).takeIf {
                it >= 0 && !preferences.getBoolean("last_check_failed", false)
            }
        }

    private fun cachedState(): AppUpdateState {
        if (preferences.getBoolean("last_check_failed", false)) return AppUpdateState.Failed
        val checkedAt = preferences.getLong("release_checked_at", -1L)
        return cachedRelease(checkedAt)?.let { release ->
            UpdatePolicy.availability(release, installedCode, preferences.getInt("dismissed", 0))?.let {
                AppUpdateState.Available(it.release, it.dismissed)
            } ?: AppUpdateState.Current(checkedAt)
        } ?: AppUpdateState.Idle
    }

    private fun cachedRelease(
        checkedAt: Long = preferences.getLong("release_checked_at", -1L)
    ): AppUpdateRelease? {
        if (preferences.getBoolean("last_check_failed", false) || checkedAt < 0 ||
            nowMillis() - checkedAt !in 0 until UPDATE_INTERVAL_MILLIS
        ) return null
        return try {
            preferences.getString("release", null)?.let(UpdatePolicy::parse)
        } catch (_: Exception) {
            null
        }
    }

    // Reuse the same validation for persisted metadata; URLs are always regenerated from the tag.
    private fun encodeCache(release: AppUpdateRelease): String =
        buildJsonObject {
            put("draft", false)
            put("prerelease", false)
            put("tag_name", release.tag)
            put("body", "Android versionCode: ${release.versionCode}")
            put(
                "assets",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("name", APK_NAME)
                            put("size", release.size)
                            put("digest", release.digest?.let(::JsonPrimitive) ?: JsonNull)
                            put("browser_download_url", release.downloadUrl)
                        }
                    )
                }
            )
        }.toString()

    private companion object {
        const val LATEST_RELEASE_URL = "https://api.github.com/repos/Codely-Solutions/zec-private/releases/latest"
        const val CHECK_BUSY_RETRY_MILLIS = 1_000L
        const val REQUEST_DEADLINE_MILLIS = 30_000L
        const val MAX_METADATA_BYTES = 1024 * 1024
        const val HTTP_OK = 200
    }
}
