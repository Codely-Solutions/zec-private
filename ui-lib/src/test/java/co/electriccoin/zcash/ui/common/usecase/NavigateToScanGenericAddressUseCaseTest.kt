package co.electriccoin.zcash.ui.common.usecase

import co.electriccoin.zcash.ui.NavigationRouter
import co.electriccoin.zcash.ui.screen.scan.ScanGenericAddressArgs
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [NavigateToScanGenericAddressUseCase] navigates to the scanner and suspends until that screen
 * returns a scan result (address + optional amount) or is dismissed (resolving to null). Results
 * tagged with a different requestId are ignored.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class NavigateToScanGenericAddressUseCaseTest {
    private val forwarded = mutableListOf<Any>()
    private val router =
        mockk<NavigationRouter>(relaxed = true) {
            every { origins } returns pickerTestOrigins()
            every { custom(any()) } answers {
                forwarded.addAll(resolvePickerCommand(firstArg()))
            }
        }
    private val useCase = NavigateToScanGenericAddressUseCase(router)

    @Test
    fun coveredScannerCannotReplaceAnotherScreenAndReattachedScannerCanFinish() =
        runTest(UnconfinedTestDispatcher()) {
            val routes = mutableListOf<Any>()
            val result = async { useCase.openContact { it.rawInput ?: it.address } }
            val args = forwarded.single() as ScanGenericAddressArgs
            useCase.requests.attach(args.requestId) { false }
            val raw = "bitcoin:example?amount=1"
            assertTrue(!useCase.onScanned("covered", null, args))
            useCase.onScanCancelled(args)
            assertTrue(result.isActive)
            useCase.requests.attach(args.requestId) { next ->
                routes.add(requireNotNull(next).invoke())
                true
            }
            assertTrue(useCase.onScanned("example", null, args, raw))
            result.await()
            assertEquals(raw, routes.single())
            verify(exactly = 0) { router.back() }
        }

    @Test
    fun scanResolvesToAddressAndAmount() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase() }
            val args = forwarded.single() as ScanGenericAddressArgs
            useCase.requests.attach(args.requestId) { router.back(); true }

            useCase.onScanned(address = "zs1address", amount = BigDecimal("1.5"), args = args)

            val scanResult = result.await()
            assertEquals("zs1address", scanResult?.address)
            assertEquals(0, BigDecimal("1.5").compareTo(scanResult?.amount))
        }

    @Test
    fun scanWithoutAmountResolvesToNullAmount() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase() }
            val args = forwarded.single() as ScanGenericAddressArgs
            useCase.requests.attach(args.requestId) { router.back(); true }

            useCase.onScanned(address = "zs1address", amount = null, args = args)

            val scanResult = result.await()
            assertEquals("zs1address", scanResult?.address)
            assertNull(scanResult?.amount)
        }

    @Test
    fun cancellationResolvesToNullAndPopsBack() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase() }
            val args = forwarded.single() as ScanGenericAddressArgs
            useCase.requests.attach(args.requestId) { router.back(); true }

            useCase.onScanCancelled(args)

            assertNull(result.await())
            verify(exactly = 1) { router.back() }
        }

    @Test
    fun ignoresResultFromADifferentRequest() =
        runTest(UnconfinedTestDispatcher()) {
            val result = async { useCase() }
            val args = forwarded.single() as ScanGenericAddressArgs
            useCase.requests.attach(args.requestId) { router.back(); true }

            useCase.onScanned(address = "stale", amount = null, args = args.copy(requestId = "stale"))
            assertTrue(result.isActive)

            useCase.onScanned(address = "fresh", amount = null, args = args)
            assertEquals("fresh", result.await()?.address)
        }
}
