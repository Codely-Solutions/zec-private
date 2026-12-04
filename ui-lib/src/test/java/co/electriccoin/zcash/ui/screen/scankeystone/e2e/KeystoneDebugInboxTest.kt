package co.electriccoin.zcash.ui.screen.scankeystone.e2e

import kotlin.test.Test
import kotlin.test.assertEquals

class KeystoneDebugInboxTest {
    @Test
    fun aNewFrameCollectorDoesNotReplayLinesFromTheSameScanner() {
        val cursor = E2eKeystoneQrFrameSource.InboxCursor()
        val firstVisit = mutableListOf<String>()
        val nextVisit = mutableListOf<String>()

        cursor.deliver(listOf(" old ", "")) { _, frame -> firstVisit += frame }
        cursor.deliver(listOf("old", "", "fresh")) { _, frame -> nextVisit += frame }

        assertEquals(listOf("old"), firstVisit)
        assertEquals(listOf("fresh"), nextVisit)
    }
}
