package app.gamenative.companion

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import timber.log.Timber
import java.io.File

/**
 * Two small text files shared with a mod the user installed in the running game, so a companion can ask the
 * game to do something by name (instead of pressing buttons) and show live data.
 *
 * Opt-in by the mod: nothing happens unless the game folder contains a `gn_companion` folder.
 *  - `command.txt`, written here: `<seq>|<name>|<argument>|`
 *  - `state.json`, written by the mod: any JSON object; `ack: {seq, ok, why}` answers the last command.
 *
 * Only these two files are ever touched, and names/arguments are limited to letters, digits and `_`, so a
 * companion cannot reach other files or slip code into the mod. Who may send is checked in [CompanionInput].
 */
class CompanionMod private constructor(private val dir: File) {
    private var lastSeq = 0L
    private val sending = Mutex()

    /** The last complete state and the file time it had. */
    private var lastGood: Pair<String, Long>? = null

    /** The mod's latest state, or null when the mod is not (or no longer) answering. */
    @Synchronized
    fun state(): JSONObject? {
        val f = File(dir, STATE)
        val time = f.lastModified()
        if (time > 0 && f.length() <= MAX_STATE_BYTES) {
            val text = runCatching { f.readText() }.getOrNull()
            val json = text?.let { runCatching { JSONObject(it) }.getOrNull() }
            if (json != null) {
                lastGood = text to time
                return json.takeIf { alive(time) }
            }
        }
        // The mod is in the middle of writing or replacing the file: that is not the same as no answer.
        return lastGood?.takeIf { alive(it.second) }?.let { JSONObject(it.first) }
    }

    private fun alive(time: Long) = System.currentTimeMillis() - time <= ALIVE_MS

    /**
     * Sends one command and waits for the mod's answer. Returns null on success, otherwise a reason.
     * One at a time: there is a single command file, and a second command would replace an unread first one.
     */
    suspend fun send(name: String, arg: String): String? = sending.withLock { sendNow(name, arg) }

    private suspend fun sendNow(name: String, arg: String): String? {
        val seq = synchronized(this) {
            lastSeq = maxOf(lastSeq + 1, System.currentTimeMillis())
            val tmp = File(dir, "$COMMAND.tmp")
            tmp.writeText("$lastSeq|$name|$arg|\n")
            if (!tmp.renameTo(File(dir, COMMAND))) return "could not write the command"
            lastSeq.toString()
        }
        val until = System.currentTimeMillis() + ANSWER_MS
        while (System.currentTimeMillis() < until) {
            delay(100)
            val ack = state()?.optJSONObject("ack") ?: continue
            if (ack.optString("seq") == seq) return if (ack.optBoolean("ok")) null else ack.optString("why").ifEmpty { "refused" }
        }
        // do not let a paused game run it minutes later
        File(dir, COMMAND).delete()
        return "no_answer"
    }

    companion object {
        const val FOLDER = "gn_companion"
        private const val COMMAND = "command.txt"
        private const val STATE = "state.json"
        private const val MAX_STATE_BYTES = 64 * 1024L
        private const val ALIVE_MS = 20_000L
        private const val ANSWER_MS = 4_000L
        private val NAME = Regex("[A-Za-z0-9_]{1,40}")
        private val ARG = Regex("[A-Za-z0-9_]{0,64}")

        fun valid(name: String, arg: String) = NAME.matches(name) && ARG.matches(arg)

        /** Files of an earlier session are removed, so an old command is never run and old data never shown. */
        fun open(gameDir: File): CompanionMod? {
            val dir = File(gameDir, FOLDER)
            if (!dir.isDirectory) return null
            File(dir, COMMAND).delete()
            File(dir, STATE).delete()
            Timber.tag("companion").i("Companion mod folder found: $dir")
            return CompanionMod(dir)
        }
    }
}
