package co.electriccoin.zcash.ui.screen.support.model

import co.electriccoin.zcash.ui.common.usecase.GetSupportUseCase
import co.electriccoin.zcash.ui.test.getAppContext
import kotlinx.coroutines.test.runTest
import org.junit.Test
import kotlin.test.assertEquals

class SupportFinancialInfoStateTest {
    @Test
    fun onlyBuildNetworkAndPlatformAccompanyErrors() = runTest {
        val report = GetSupportUseCase(getAppContext())().toSupportString()
        assertEquals(
            listOf("App version", "Commit", "Network", "Platform", "System API"),
            report.trimEnd().lines().map { it.substringBefore(':') },
        )
    }
}
