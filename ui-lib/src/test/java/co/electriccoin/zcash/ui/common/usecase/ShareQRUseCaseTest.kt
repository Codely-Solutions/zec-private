package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.provider.WalletWriteAccess
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "es")
@OptIn(ExperimentalCoroutinesApi::class)
class ShareQRUseCaseTest {
    @Test
    fun currentFailureShowsOnlyGenericFeedbackAndRevocationStaysSilent() = runTest {
        val app = RuntimeEnvironment.getApplication()
        val writes = WalletWriteAccess()
        val image = ShareImageUseCase(app, mockk(), writes)
        val share = ShareQRUseCase(image, app)
        suspend fun attempt(data: String, allowed: Boolean = true) =
            share(data, stringRes("sensitive"), stringRes("chooser"), "test_", isAllowed = { allowed })

        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            assertFalse(attempt("", allowed = false))
            assertEquals(0, ShadowToast.shownToastCount())
            assertFalse(attempt(""))
            assertEquals(app.getString(R.string.qr_share_failed), ShadowToast.getTextOfLatestToast())
            image.scheduleCleanup = { error("synthetic failure") }
            assertFalse(attempt("synthetic"))
            assertEquals(2, ShadowToast.shownToastCount())
            image.scheduleCleanup = { throw CancellationException() }
            assertFailsWith<CancellationException> { attempt("synthetic") }
            writes.beginReset()
            assertFalse(attempt(""))
            assertEquals(2, ShadowToast.shownToastCount())
        } finally {
            Dispatchers.resetMain()
        }
    }
}
