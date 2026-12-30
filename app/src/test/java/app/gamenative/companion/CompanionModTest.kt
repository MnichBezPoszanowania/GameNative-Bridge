package app.gamenative.companion

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class CompanionModTest {
    @get:Rule
    val tmp = TemporaryFolder()
    private lateinit var dir: File
    private lateinit var state: File
    private lateinit var command: File
    private lateinit var mod: CompanionMod

    @Before
    fun open() {
        dir = tmp.newFolder("gn_companion")
        state = File(dir, "state.json")
        command = File(dir, "command.txt")
        mod = CompanionMod.open(tmp.root)!!
    }

    @Test
    fun `no folder, no mod`() = assertNull(CompanionMod.open(tmp.newFolder("other")))

    @Test
    fun `files of the last session are removed`() {
        state.writeText("{}"); command.writeText("1|x||")
        assertNotNull(CompanionMod.open(tmp.root))
        assertFalse(state.exists() || command.exists())
    }

    @Test
    fun `a half written or replaced file keeps the last state`() {
        assertNull(mod.state())
        state.writeText("""{"hp":5}""")
        assertEquals(5, mod.state()!!.getInt("hp"))
        state.writeText("""{"hp":""")
        assertEquals(5, mod.state()!!.getInt("hp"))
        state.writeText("")
        assertEquals(5, mod.state()!!.getInt("hp"))
        state.delete()
        assertEquals(5, mod.state()!!.getInt("hp"))
        state.writeText("""{"hp":6}""")
        assertEquals(6, mod.state()!!.getInt("hp"))
    }

    @Test
    fun `a mod that stopped writing has no state`() {
        state.writeText("""{"hp":5}""")
        assertNotNull(mod.state())
        state.setLastModified(System.currentTimeMillis() - 60_000)
        assertNull(mod.state())
        state.delete()
        assertNull(mod.state())
    }

    @Test
    fun `two commands at once both reach the mod`() = runBlocking {
        val ran = mutableListOf<String>()
        val game = launch(Dispatchers.IO) {
            var last = ""
            while (true) {
                val parts = runCatching { command.readText() }.getOrNull()?.split('|')
                if (parts != null && parts.size > 2 && parts[0] != last) {
                    last = parts[0]
                    ran += parts[1]
                    command.delete() // renaming onto an existing file fails on Windows, where this test may run
                    state.writeText("""{"ack":{"seq":"$last","ok":${parts[1] != "bad"},"why":"no"}}""")
                }
                delay(300)
            }
        }
        val a = async(Dispatchers.IO) { mod.send("one", "") }
        val b = async(Dispatchers.IO) { mod.send("bad", "") }
        assertNull(a.await())
        assertEquals("no", b.await())
        game.cancel()
        assertEquals(setOf("one", "bad"), ran.toSet())
    }

    @Test
    fun `an unanswered command is taken back`() = runBlocking {
        assertEquals("no_answer", mod.send("one", ""))
        assertFalse(command.exists())
    }

    @Test
    fun `only plain names are valid`() {
        assertTrue(CompanionMod.valid("drop_1", ""))
        assertFalse(CompanionMod.valid("a|b", ""))
        assertFalse(CompanionMod.valid("a", "../x"))
        assertFalse(CompanionMod.valid("", ""))
    }
}
