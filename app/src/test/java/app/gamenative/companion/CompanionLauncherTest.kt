package app.gamenative.companion

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionLauncherTest {
    @Test
    fun `a companion opens only for the games it lists`() {
        assertTrue(CompanionLauncher.handles("STEAM:480, steam:12", "STEAM:12"))
        assertFalse(CompanionLauncher.handles("STEAM:480", "STEAM:48"))
        assertFalse(CompanionLauncher.handles("STEAM:480", "GOG:480"))
        assertFalse(CompanionLauncher.handles(null, "STEAM:480"))
    }
}
