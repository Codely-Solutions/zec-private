package co.electriccoin.zcash.ui.common.usecase

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import co.electriccoin.zcash.ui.common.provider.GetVersionInfoProvider
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.util.FileShareUtil
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.OutputStream
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ShareImageUseCaseTest {
    @get:Rule val directory = TemporaryFolder()

    private val context = mockk<Context>()
    private val intent = mockk<Intent>()
    private val versionInfo = mockk<GetVersionInfoProvider> { every { this@mockk.invoke() } returns mockk() }
    private val walletWrites = WalletWriteAccess()
    private val share = ShareImageUseCase(context, versionInfo, walletWrites)

    @BeforeTest
    fun setUp() {
        share.scheduleCleanup = { file -> assertEquals(0L, file.length()) }
        every { context.cacheDir } returns directory.root
        mockkObject(FileShareUtil)
        every {
            FileShareUtil.newShareContentIntent(context, any<File>(), any(), any(), any(), any())
        } returns intent
    }

    @AfterTest
    fun tearDown() {
        Dispatchers.resetMain()
        unmockkObject(FileShareUtil)
    }

    @Test
    fun cleanupTimeoutPreventsEncodingAndReleasesWalletWrites() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val image = bitmap()
        share.scheduleCleanup = { throw java.util.concurrent.TimeoutException() }
        assertFalse(shareDeposit(image))
        verify(exactly = 0) { image.compress(any(), any(), any()) }
        verify(exactly = 0) { context.startActivity(any()) }
        assertTrue(stagedFiles().isEmpty())
        walletWrites.beginReset()
        walletWrites.finishReset()
    }

    @Test
    fun cancellationInterruptsCleanupAdmissionBeforeEncoding() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val image = bitmap()
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        share.scheduleCleanup = {
            entered.complete(Unit)
            release.await(5, java.util.concurrent.TimeUnit.SECONDS)
        }
        val sharing = launch { shareDeposit(image) }
        try {
            entered.await()
            sharing.cancel()
            sharing.join()
            assertTrue(stagedFiles().isEmpty())
            verify(exactly = 0) { image.compress(any(), any(), any()) }
            verify(exactly = 0) { context.startActivity(any()) }
        } finally {
            release.countDown()
        }
    }

    @Test
    fun missingReservationIsNeverRecreatedAfterCleanup() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        share.scheduleCleanup = { check(it.delete()) }
        assertFalse(shareDeposit(bitmap()))
        assertTrue(stagedFiles().isEmpty())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun chooserFailureRemovesTheStagedImageAndPreservesUnrelatedFiles() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val unrelated = createUnrelatedFile()
        every { context.startActivity(intent) } answers {
            assertTrue(stagedFiles().single().length() > 0)
            throw ActivityNotFoundException()
        }

        assertFalse(shareDeposit(bitmap()))

        assertTrue(stagedFiles().isEmpty())
        assertEquals("keep", unrelated.readText())
        verify(exactly = 1) { context.startActivity(intent) }
    }

    @Test
    fun cancellationDuringStagingRemovesTheImageWithoutLaunching() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val unrelated = createUnrelatedFile()
        val operation = launch(start = CoroutineStart.LAZY) {
            val owner = checkNotNull(coroutineContext[Job])
            shareDeposit(bitmap { owner.cancel() })
        }

        operation.join()

        assertTrue(operation.isCancelled)
        assertTrue(stagedFiles().isEmpty())
        assertEquals("keep", unrelated.readText())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun aDeniedSharePreservesThePreviouslyHandedOffQr() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        every { context.startActivity(intent) } returns Unit
        assertTrue(shareDeposit(bitmap()))
        val first = stagedFiles().single()
        val bytes = first.readBytes().toList()

        var allowed = true
        assertFalse(shareDeposit(bitmap { allowed = false }, isAllowed = { allowed }))
        assertEquals(listOf(first), stagedFiles().toList())
        assertEquals(bytes, first.readBytes().toList())
        verify(exactly = 1) { context.startActivity(intent) }
    }

    @Test
    fun aQrPreparedBeforeResetCannotBeStagedInTheReplacementWallet() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val previousWallet = share.captureWalletToken()
        walletWrites.beginReset()
        walletWrites.finishReset()
        walletWrites.replaceWallet {}

        val image = bitmap()
        assertFalse(shareDeposit(image, walletToken = previousWallet))
        verify(exactly = 0) { image.compress(any(), any(), any()) }
        verify(exactly = 0) { context.startActivity(any()) }
    }

    @Test
    fun resetCanFinishDuringCleanupAdmissionAndRefusesThePreviousWalletsChooser() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val staged = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        share.scheduleCleanup = {
            staged.complete(Unit)
            runBlocking { kotlinx.coroutines.withTimeout(5_000L) { resume.await() } }
        }
        val image = bitmap()
        val sharing = async { shareDeposit(image) }
        staged.await()
        val reset = async {
            walletWrites.beginReset()
            DeleteLegacySharedExportsUseCase(context)()
            walletWrites.finishReset()
        }
        try {
            reset.await()
            assertTrue(stagedFiles().isEmpty())
        } finally {
            resume.complete(Unit)
        }

        assertFalse(sharing.await())
        verify(exactly = 0) { image.compress(any(), any(), any()) }
        assertTrue(stagedFiles().isEmpty())
        verify(exactly = 0) { context.startActivity(any()) }
    }

    private suspend fun shareDeposit(
        bitmap: Bitmap,
        isAllowed: () -> Boolean = { true },
        walletToken: Long = share.captureWalletToken(),
    ) =
        share(
            bitmap,
            sharePickerText = "Synthetic share",
            filePrefix = DEPOSIT_QR_FILENAME_PREFIX,
            fileSuffix = ".png",
            isAllowed = isAllowed,
            walletToken = walletToken,
        )

    private fun bitmap(onWrite: () -> Unit = {}) = mockk<Bitmap> {
        every { compress(any(), any(), any()) } answers {
            thirdArg<OutputStream>().write(1)
            onWrite()
            true
        }
    }

    private fun cache() = directory.root.resolve(CACHE_SUBDIR)

    private fun createUnrelatedFile() =
        cache().apply { mkdir() }.resolve("unrelated.png").apply { writeText("keep") }

    private fun stagedFiles() = cache().listFiles { file -> file.name.startsWith(DEPOSIT_QR_FILENAME_PREFIX) }.orEmpty()
}

private const val DEPOSIT_QR_FILENAME_PREFIX = "swap_deposit_address_"
