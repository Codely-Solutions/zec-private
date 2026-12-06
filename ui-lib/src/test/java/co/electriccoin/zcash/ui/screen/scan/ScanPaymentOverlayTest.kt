package co.electriccoin.zcash.ui.screen.scan

import co.electriccoin.zcash.ui.ActiveNavigationEntry
import co.electriccoin.zcash.ui.common.model.AppAccessSession
import co.electriccoin.zcash.ui.common.repository.GiftCardLinkStoreImpl
import co.electriccoin.zcash.ui.common.usecase.OnZip321ScannedUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase
import co.electriccoin.zcash.ui.common.usecase.Zip321ParseUriValidationUseCase.Zip321ParseUriValidation
import co.electriccoin.zcash.ui.screen.error.NavigateToErrorUseCase
import co.electriccoin.zcash.ui.screen.redeemgift.RecordingNavigationRouter
import co.electriccoin.zcash.ui.screen.redeemgift.navigateToRedeemGiftCard
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class ScanPaymentOverlayTest {
    private val dispatcher = StandardTestDispatcher()
    private val navigation = RecordingNavigationRouter()
    private val appAccess = AppAccessSession().apply { unlock() }
    private val initialVisit = ActiveNavigationEntry("scanner", null, foregroundActivation = 1)

    @BeforeTest
    fun prepare() {
        Dispatchers.setMain(dispatcher)
        navigation.activeEntry.value = initialVisit
    }

    @AfterTest
    fun reset() = Dispatchers.resetMain()

    @Test
    fun anUnrelatedRouteDoesNotClearPreviousScannerFeedback() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage()
        val owns = assertNotNull(scanner.inputOwner?.captureForegroundAction())
        navigation.deferOwnedDelivery = true
        scanner.onScanned(PAYMENT, owns)
        runCurrent()

        navigation.activeEntry.value = ActiveNavigationEntry("unrelated-route", null)
        navigation.deliverOwnedCommands()
        runCurrent()
        navigation.activeEntry.value = initialVisit.copy(foregroundActivation = 2)
        scanner.onResumed()

        assertTrue(navigation.forwardedRoutes.isEmpty())
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
    }

    @Test
    fun theScannerClearsItsOwnAcknowledgedOverlayWhenItResumes() = runTest(dispatcher) {
        val scanner = scannerShowingWrongImage()
        val owns = assertNotNull(scanner.inputOwner?.captureForegroundAction())
        scanner.onScanned(PAYMENT, owns)
        runCurrent()

        assertEquals(1, navigation.forwardedRoutes.size)
        assertEquals(ScanValidationState.VALID, scanner.state.value)
        navigation.activeEntry.value = initialVisit.copy(foregroundActivation = 2)
        scanner.onResumed()
        assertEquals(ScanValidationState.NONE, scanner.state.value)
    }

    private fun TestScope.scannerShowingWrongImage(): ScanZashiAddressVM {
        val parser = mockk<Zip321ParseUriValidationUseCase> {
            coEvery { this@mockk.invoke(PAYMENT) } returns Zip321ParseUriValidation.Valid(
                PAYMENT, mockk { every { payments } returns listOf(mockk(), mockk()) },
            )
        }
        val scanner = ScanZashiAddressVM(
            ScanArgs(ScanFlow.HOMEPAGE), mockk(), parser, mockk(),
            OnZip321ScannedUseCase(mockk(), navigation, mockk(), NavigateToErrorUseCase(navigation)),
            navigateToRedeemGiftCard(GiftCardLinkStoreImpl(), navigation), navigation, appAccess, initialVisit.id,
        )
        scanner.onImageScanned(ImageToQrCodeResult.NoCode)
        runCurrent()
        assertEquals(ScanValidationState.INVALID_IMAGE, scanner.state.value)
        return scanner
    }

    private companion object {
        const val PAYMENT = "synthetic-zcash-request"
    }
}
