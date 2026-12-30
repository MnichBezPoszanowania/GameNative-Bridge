package app.gamenative.companion

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CompanionEventsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @After
    fun stop() = CompanionEvents.gameStopped("test")

    private fun start(id: Int) = CompanionEvents.gameStarted(context, "CUSTOM_GAME_$id", "CUSTOM_GAME", null)

    private fun achievements(): List<String> {
        val a = CompanionEvents.stateJson().getJSONObject("game").getJSONArray("achievements")
        return (0 until a.length()).map { a.getJSONObject(it).getString("name") }
    }

    private fun typesAfter(seq: Long) =
        CompanionEvents.eventsAfter(seq).map { JSONObject(it.second).getString("type") }

    @Test
    fun `achievements earned earlier are in the state although the watcher reports them before the start`() {
        CompanionEvents.achievementsKnown(101, listOf("FIRST", "SECOND"))
        start(101)
        assertEquals(listOf("FIRST", "SECOND"), achievements())
    }

    @Test
    fun `another game's achievements are not taken over`() {
        CompanionEvents.achievementsKnown(101, listOf("FIRST"))
        start(102)
        assertEquals(emptyList<String>(), achievements())
    }

    @Test
    fun `game_stopped is the last event of a session`() {
        val before = CompanionEvents.stateJson().getLong("seq")
        start(103)
        CompanionEvents.gameStopped("quit")
        // longer than one round of the poll loop
        Thread.sleep(2_500)
        val types = typesAfter(before)
        assertEquals("game_started", types.first())
        assertEquals("game_stopped", types.last())
        assertEquals(1, types.count { it == "game_stopped" })
        assertFalse(CompanionEvents.isGameRunning())
    }

    @Test
    fun `starting a second game replaces the first`() {
        start(104)
        start(105)
        assertTrue(CompanionEvents.isGameRunning())
        assertEquals(105, CompanionEvents.stateJson().getJSONObject("game").getInt("appId"))
    }
}
