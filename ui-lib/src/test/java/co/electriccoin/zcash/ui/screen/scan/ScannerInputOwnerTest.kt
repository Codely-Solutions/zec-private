package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ScannerInputOwnerTest {
    @Test
    fun restrictedGalleryReleasesCameraAndAllowsRetry() = runTest {
        val owner = Fixture().owner
        val camera = owner.awaitCameraDelivery()
        val stale = owner.captureCameraDelivery(camera)
        var errors = 0
        owner.launchGallery({ true }, { errors++ }) { throw SecurityException() }
        assertEquals(1, errors)
        assertNull(owner.takeGalleryRequest())
        assertFalse(stale())
        assertTrue(camera())
        owner.launchGallery({ true }, { errors++ }) { }
        assertFalse(camera())
        assertNotNull(owner.takeGalleryRequest())
        assertEquals(1, errors)
    }

    @Test
    fun pickerResultBeforeResumeWaitsForTheOriginalVisitAndExpiresDuringDecode() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.owner.beginGalleryRequest())
        assertFalse(fixture.owner.beginGalleryRequest())
        val request = assertNotNull(fixture.owner.takeGalleryRequest())
        assertNull(fixture.owner.takeGalleryRequest())
        fixture.setVisit(resumed = false, activation = 2)

        val delivery = async { request.awaitResultDelivery() }
        runCurrent()
        assertFalse(delivery.isCompleted)

        fixture.setVisit(resumed = true, activation = 3)
        val canDeliver = assertNotNull(delivery.await())
        assertTrue(canDeliver())

        fixture.setVisit(resumed = false, activation = 4)
        fixture.setVisit(resumed = true, activation = 5)
        assertFalse(canDeliver())
    }

    @Test
    fun pickerCannotUseANewerGrantOrAnotherVisitOfTheSameEntry() = runTest {
        val fixture = Fixture()
        assertTrue(fixture.owner.beginGalleryRequest())
        val beforeLock = assertNotNull(fixture.owner.takeGalleryRequest())
        fixture.appAccess.lock()
        fixture.appAccess.unlock()
        assertNull(beforeLock.awaitResultDelivery())

        assertTrue(fixture.owner.beginGalleryRequest())
        fixture.setVisit(resumed = true, activation = 3, visit = 2)
        val beforeRouteChange = assertNotNull(fixture.owner.takeGalleryRequest())
        assertNull(beforeRouteChange.awaitResultDelivery())
        assertTrue(fixture.owner.beginGalleryRequest())
        val fresh = assertNotNull(fixture.owner.takeGalleryRequest())
        val canDeliver = assertNotNull(fresh.awaitResultDelivery())
        assertTrue(canDeliver())
    }

    @Test
    fun galleryOwnsInputDuringDecodeAndAnOldCameraResultCannotResume() = runTest {
        val fixture = Fixture()
        val owner = fixture.owner
        val oldCamera = owner.captureCameraDelivery(owner.awaitCameraDelivery())
        assertTrue(oldCamera())
        assertTrue(owner.beginGalleryRequest())
        assertFalse(oldCamera())

        val request = assertNotNull(owner.takeGalleryRequest())
        val decoding = CompletableDeferred<Unit>()
        var galleryDelivered = false
        val result = launch {
            val permits = assertNotNull(request.awaitResultDelivery())
            try {
                decoding.await()
                galleryDelivered = permits()
            } finally {
                owner.finishGalleryRequest(request)
            }
        }
        runCurrent()
        val cameraCanOffer = owner.awaitCameraDelivery()
        assertFalse(cameraCanOffer())
        assertFalse(owner.beginGalleryRequest())
        decoding.complete(Unit)
        result.join()
        assertTrue(galleryDelivered)
        assertTrue(cameraCanOffer())
        assertFalse(oldCamera())
    }

    @Test
    fun aForegroundFrameCannotBeReusedAfterResumingTheSameEntry() {
        val fixture = Fixture()
        val beforePause = assertNotNull(fixture.owner.captureForegroundAction())
        fixture.setVisit(resumed = false, activation = 2)
        assertNull(fixture.owner.captureForegroundAction())
        fixture.setVisit(resumed = true, activation = 3)
        assertFalse(beforePause())
        assertTrue(assertNotNull(fixture.owner.captureForegroundAction())())
    }

    @Test
    fun theGalleryButtonFromAnEarlierGrantCannotLaunchAPicker() = runTest {
        val fixture = Fixture()
        val original = assertNotNull(fixture.owner.galleryStartChanges().first())
        fixture.appAccess.lock()
        fixture.appAccess.unlock()
        assertFalse(fixture.owner.beginGalleryRequest(original))
        val current = assertNotNull(fixture.owner.galleryStartChanges().first())
        assertTrue(fixture.owner.beginGalleryRequest(current))
    }

    @Test
    fun cameraFramesDoNotQueueBehindActiveProcessing() = runTest {
        val frames = Channel<String?>(Channel.UNLIMITED)
        val first = Job()
        val delivered = mutableListOf<String>()
        val pump = launch {
            frames.receiveAsFlow().deliverCameraDetections({ true }) { text, _ ->
                delivered += text
                if (text == "first") first else Job().apply { complete() }
            }
        }
        frames.send("first")
        frames.send("first")
        frames.send("next")
        runCurrent()
        assertEquals(listOf("first"), delivered)

        first.complete()
        frames.send("first")
        frames.send("next")
        frames.send("next")
        frames.close()
        pump.join()
        assertEquals(listOf("first", "next"), delivered)
    }

    @Test
    fun aNewForegroundCollectionCanOfferTheSameCodeAgain() = runTest {
        val delivered = mutableListOf<String>()
        val frames = flowOf("same", "same")
        repeat(2) {
            frames.deliverCameraDetections({ true }) { text, _ ->
                delivered += text
                Job().apply { complete() }
            }
        }
        assertEquals(listOf("same", "same"), delivered)
    }

    @Test
    fun aCodeCanBeRetriedAfterItLeavesAndReentersTheCameraFrame() = runTest {
        val delivered = mutableListOf<String>()
        flowOf("same", "same", null, "same", "same").deliverCameraDetections({ true }) { text, _ ->
            delivered += text
            Job().apply { complete() }
        }
        assertEquals(listOf("same", "same"), delivered)
    }

    @Test
    fun aFrameIgnoredByTheConsumerCanBeOfferedAgain() = runTest {
        var canAccept = false
        val delivered = mutableListOf<String>()
        val frames = flow {
            emit("same")
            canAccept = true
            emit("same")
            emit("same")
        }
        frames.deliverCameraDetections({ true }) { text, _ ->
            if (canAccept) {
                delivered += text
                Job().apply { complete() }
            } else {
                null
            }
        }
        assertEquals(listOf("same"), delivered)
    }

    private class Fixture {
        private val entry = MutableStateFlow<ActiveNavigationEntry?>(scannerEntry(true, 1, 1))
        val appAccess = AppAccessSession().apply { unlock() }
        private val router = mockk<NavigationRouter> {
            every { activeEntry } returns entry
        }
        val owner = ScannerInputOwner(router, appAccess, "scan")

        fun setVisit(resumed: Boolean, activation: Long, visit: Long = 1) {
            entry.value = scannerEntry(resumed, activation, visit)
        }

        private fun scannerEntry(resumed: Boolean, activation: Long, visit: Long) =
            ActiveNavigationEntry(
                id = "scan",
                route = null,
                hostResumed = resumed,
                routeActivation = visit,
                foregroundActivation = activation,
            )
    }
}
