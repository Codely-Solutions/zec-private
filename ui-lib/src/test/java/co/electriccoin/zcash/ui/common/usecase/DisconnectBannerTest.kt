package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.common.repository.HomeMessageData
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

@OptIn(ExperimentalCoroutinesApi::class)
class DisconnectBannerTest {
    @Test
    fun reconnectOrBackupCancelsPendingWarningAndSustainedLossStillShowsIt() = runTest {
        val messages = MutableStateFlow<HomeMessageData?>(HomeMessageData.EnableTor)
        val visible = mutableListOf<HomeMessageData?>()
        messages.withDisconnectGrace().onEach { visible += it }.launchIn(backgroundScope)
        advanceTimeBy(1_001)
        assertEquals(HomeMessageData.EnableTor, visible.last())
        messages.value = HomeMessageData.Disconnected
        runCurrent()
        assertNull(visible.last())
        advanceTimeBy(19_000)
        assertNull(visible.last())
        messages.value = HomeMessageData.Backup
        advanceTimeBy(2_000)
        assertEquals(HomeMessageData.Backup, visible.last())
        messages.value = HomeMessageData.Disconnected
        advanceTimeBy(3_000)
        messages.value = null
        advanceTimeBy(21_000)
        assertEquals(0, visible.count { it == HomeMessageData.Disconnected })
        messages.value = HomeMessageData.Disconnected
        advanceTimeBy(20_000)
        assertNull(visible.last())
        runCurrent()
        assertEquals(HomeMessageData.Disconnected, visible.last())
    }

    @Test
    fun advancingProgressReplacesVisibleDisconnectWithoutWaitingForQuiet() = runTest {
        val messages = MutableStateFlow<HomeMessageData?>(null)
        val visible = mutableListOf<HomeMessageData?>()
        messages.withDisconnectGrace().onEach { visible += it }.launchIn(backgroundScope)
        val updates =
            listOf(HomeMessageData.Syncing(1f), HomeMessageData.Restoring(false, 2f), HomeMessageData.Resyncing(3f))
        for (progress in updates) {
            messages.value = HomeMessageData.Disconnected
            advanceTimeBy(20_001)
            assertEquals(HomeMessageData.Disconnected, visible.last())
            messages.value = progress
            runCurrent()
            assertEquals(progress, visible.last())
        }
    }
}
