package app.gamenative.service.cloud

import app.gamenative.enums.SyncResult
import org.junit.Assert.assertEquals
import org.junit.Test

class ExitCloudSyncResultTest {
    @Test
    fun `only a finished sync counts as saved in the cloud`() {
        val saved = SyncResult.entries.filter(ExitCloudSync::savesAreInCloud)
        assertEquals(listOf(SyncResult.Success, SyncResult.UpToDate), saved)
        assertEquals("a sync that never ran", false, ExitCloudSync.savesAreInCloud(null))
    }
}
