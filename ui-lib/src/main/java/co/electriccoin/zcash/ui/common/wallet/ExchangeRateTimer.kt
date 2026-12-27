package co.electriccoin.zcash.ui.common.wallet

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transformLatest
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** A new timestamp cancels the previous timer. Only a real expiry may request an automatic refresh. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Instant?>.rateDeadlineReached(
    duration: Duration,
    onExpiry: suspend (Instant) -> Unit = {},
): Flow<Boolean> =
    transformLatest { timestamp ->
        if (timestamp == null) {
            emit(false)
            return@transformLatest
        }
        val age = Clock.System.now() - timestamp
        if (age >= Duration.ZERO) {
            if (age < duration) {
                emit(false)
                delay(duration - age)
            }
            onExpiry(timestamp)
        }
        // A clock rollback invalidates the quote but manual refresh must remain available.
        emit(true)
    }.distinctUntilChanged()
