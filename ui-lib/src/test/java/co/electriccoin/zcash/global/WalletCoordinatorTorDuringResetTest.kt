package co.electriccoin.zcash.global

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalCoroutinesApi::class)
class WalletCoordinatorTorDuringResetTest {
    @Test
    fun coldResetCanWithdrawWalletWithoutReadingEncryptedTorSetting() = runTest {
        val suppressed = MutableStateFlow(true)
        val actual = MutableStateFlow<Boolean?>(false)
        val values = mutableListOf<Boolean?>()
        backgroundScope.launch {
            observeTorForWalletSdk(suppressed) {
                check(!suppressed.value) { "Encrypted Tor preference opened during Reset" }
                actual
            }.collect { values += it }
        }
        runCurrent()
        assertEquals(listOf<Boolean?>(true), values)

        suppressed.value = false
        runCurrent()
        assertEquals(listOf<Boolean?>(true, false), values)

        suppressed.value = true
        runCurrent()
        actual.value = true
        runCurrent()
        assertEquals(listOf<Boolean?>(true, false), values)
    }
}
