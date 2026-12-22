package co.electriccoin.zcash.ui.common.repository

import cash.z.ecc.android.sdk.Synchronizer
import co.electriccoin.zcash.ui.common.provider.SynchronizerProvider
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ApplicationStateRepositoryTest {
    @Test
    fun staleEngineCannotReceiveLifecycleEventsWhileReplacementIsPending() = runTest {
        val retired = mockk<Synchronizer>(relaxed = true)
        val active = mockk<Synchronizer>(relaxed = true)
        val engines = MutableStateFlow<Synchronizer?>(retired)
        val foreground = MutableStateFlow(true)
        val provider = mockk<SynchronizerProvider> {
            every { synchronizer } returns engines
            every { isCurrentSynchronizer(any()) } answers { firstArg<Synchronizer>() === active }
        }
        val repository = ApplicationStateRepositoryImpl(
            mockk(), mockk { every { isInForeground } returns foreground }, provider,
        )
        backgroundScope.launch { repository.notifySynchronizerOnApplicationState() }
        runCurrent()
        foreground.value = false
        runCurrent()
        engines.value = active
        runCurrent()
        foreground.value = true
        runCurrent()
        coVerify(exactly = 0) { retired.onForeground() }
        coVerify(exactly = 0) { retired.onBackground() }
        coVerify(exactly = 1) { active.onBackground() }
        coVerify(exactly = 1) { active.onForeground() }
    }
}
