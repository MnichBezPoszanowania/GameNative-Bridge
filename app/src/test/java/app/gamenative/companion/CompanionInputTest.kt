package app.gamenative.companion

import com.winlator.inputcontrols.ExternalController
import com.winlator.inputcontrols.GamepadState
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
class CompanionInputTest {
    private fun parse(steps: String) = CompanionInput.parse(JSONObject("""{"steps":[$steps]}"""))

    @Test
    fun `tap is a press and a release`() {
        assertEquals(listOf(120L, 200L), parse("""{"tap":"A","ms":120,"gap":200}""").map { it.waitMs })
    }

    @Test
    fun `a negative time cannot make room for a longer macro`() {
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"down":"A","ms":-60000},{"wait":15000},{"wait":15000}""")
        }
    }

    @Test
    fun `huge times are refused instead of overflowing`() {
        assertThrows(IllegalArgumentException::class.java) {
            parse("""{"wait":9223372036854775807},{"wait":9223372036854775807}""")
        }
    }

    @Test
    fun `unknown buttons are refused`() {
        assertThrows(IllegalArgumentException::class.java) { parse("""{"tap":"HOME"}""") }
    }

    @Test
    fun `stick values that are no number count as centred`() {
        val s = GamepadState()
        parse("""{"stick":"L","x":"NaN","y":-5}""").single().apply(s)
        assertEquals(0f, s.thumbLX, 0f)
        assertEquals(-1f, s.thumbLY, 0f)
    }

    @Test
    fun `a cancelled macro lets go before the next one presses`() = runBlocking {
        val seen = Collections.synchronizedList(mutableListOf<String>())
        val pressed = CountDownLatch(1)
        fun log(who: String) = { o: GamepadState? ->
            // the slow release of the first macro is what used to wipe the second one's press
            if (o == null && who == "first") Thread.sleep(200)
            seen += if (o == null) "$who released" else "$who pressed"
            if (o != null) pressed.countDown()
        }
        val hold = parse("""{"down":"A","ms":10000}""")
        val tap = parse("""{"down":"B","ms":50}""")
        val ends = Collections.synchronizedList(mutableListOf<String>())
        val first = CompanionInput.play(hold, null, { true }, log("first")) { s, _ -> ends += s }
        assertTrue(pressed.await(5, TimeUnit.SECONDS))
        first.cancel()
        val second = CompanionInput.play(tap, first, { true }, log("second")) { s, _ -> ends += s }
        withTimeout(5_000) { second.join() }
        assertEquals(listOf("first pressed", "first released", "second pressed", "second released"), seen)
        assertEquals(listOf("cancelled", "done"), ends)
    }

    @Test
    fun `the macro stops when the game is gone`() = runBlocking {
        var end: Pair<String, String?>? = null
        withTimeout(5_000) {
            CompanionInput.play(parse("""{"tap":"A"}"""), null, { false }, {}) { s, e -> end = s to e }.join()
        }
        assertEquals("failed" to "game ended", end)
    }

    @Test
    fun `button index is the one the pad state uses`() {
        val s = GamepadState()
        parse("""{"down":"START"}""").single().apply(s)
        assertEquals(1 shl ExternalController.IDX_BUTTON_START.toInt(), s.buttons.toInt())
    }
}
