package co.electriccoin.zcash.ui.screen.swap.slippage

import co.electriccoin.zcash.ui.R
import co.electriccoin.zcash.ui.common.model.SwapMode
import co.electriccoin.zcash.ui.common.usecase.NavigateToSlippageUseCase
import co.electriccoin.zcash.ui.design.util.stringRes
import io.mockk.verify
import io.mockk.mockk
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [SwapSlippageVM] seeds its picker from the slippage passed in args, warns when the selection is
 * below the default, and routes confirm/back through [NavigateToSlippageUseCase] instead of the
 * repository.
 */
class SwapSlippageVMTest {
    @Test
    fun seedsPickerFromArgsCurrentSlippage() {
        val vm = vm(currentSlippage = "5")

        assertEquals(BigDecimal("5"), vm.state.value.picker.amount)
    }

    @Test
    fun warnsWhenSelectionBelowDefault() {
        assertNotNull(vm(currentSlippage = "1").state.value.warning)
        assertNull(vm(currentSlippage = "2").state.value.warning)
    }

    @Test
    fun aPreviousConfirmCannotAcceptANewValidLimit() {
        val route = mockk<NavigateToSlippageUseCase>(relaxed = true)
        val args = args(currentSlippage = "1")
        val vm = SwapSlippageVM(args, route)
        val old = vm.state.value
        old.picker.onAmountChange(BigDecimal("10"))
        old.primary.onClick()
        verify(exactly = 0) { route.onSelected(any(), any()) }

        val updated = vm.state.value
        assertEquals(BigDecimal("10"), updated.picker.amount)
        assertEquals(SwapSlippageInfoState.Mode.HIGH, updated.info?.mode)
        assertNull(updated.warning)
        updated.primary.onClick()
        verify(exactly = 1) { route.onSelected(BigDecimal("10"), args) }
    }

    @Test
    fun confirmRoutesSelectionThroughUseCase() {
        val navigateToSlippage = mockk<NavigateToSlippageUseCase>(relaxed = true)
        val args = args(currentSlippage = "5")
        val vm = SwapSlippageVM(args = args, navigateToSlippage = navigateToSlippage)

        vm.state.value.primary
            .onClick()

        verify(exactly = 1) { navigateToSlippage.onSelected(BigDecimal("5"), args) }
    }

    @Test
    fun confirmRejectsSlippageAboveTheLimitAndAcceptsTheLimit() {
        val navigateToSlippage = mockk<NavigateToSlippageUseCase>(relaxed = true)
        val args = args(currentSlippage = "30")
        val vm = SwapSlippageVM(args = args, navigateToSlippage = navigateToSlippage)

        val staleConfirm = vm.state.value.primary
        assertTrue(staleConfirm.isEnabled)
        vm.state.value.picker.onAmountChange(BigDecimal("30.01"))
        assertFalse(vm.state.value.primary.isEnabled)
        staleConfirm.onClick()
        vm.state.value.picker.onAmountChange(BigDecimal("0.009"))
        assertFalse(vm.state.value.primary.isEnabled)
        assertEquals(stringRes(R.string.private_swap_slippage_precision), vm.state.value.info?.title)
        staleConfirm.onClick()
        verify(exactly = 0) { navigateToSlippage.onSelected(any(), any()) }

        vm.state.value.picker.onAmountChange(BigDecimal("30"))
        assertTrue(vm.state.value.primary.isEnabled)
        vm.state.value.primary.onClick()
        verify(exactly = 1) { navigateToSlippage.onSelected(BigDecimal("30"), args) }
    }

    @Test
    fun backRoutesCancellationThroughUseCase() {
        val navigateToSlippage = mockk<NavigateToSlippageUseCase>(relaxed = true)
        val args = args(currentSlippage = "5")
        val vm = SwapSlippageVM(args = args, navigateToSlippage = navigateToSlippage)

        vm.state.value.onBack()

        verify(exactly = 1) { navigateToSlippage.onSelectionCancelled(args) }
    }

    private fun args(currentSlippage: String) =
        SwapSlippageArgs(currentSlippage = currentSlippage, fiatAmount = null, mode = SwapMode.EXACT_INPUT)

    private fun vm(currentSlippage: String) =
        SwapSlippageVM(
            args = args(currentSlippage),
            navigateToSlippage = mockk(relaxed = true)
        )
}
