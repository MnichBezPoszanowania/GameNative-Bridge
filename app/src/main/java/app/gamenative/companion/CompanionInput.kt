package app.gamenative.companion

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import app.gamenative.ui.util.SnackbarManager
import androidx.core.app.NotificationCompat
import com.winlator.inputcontrols.ExternalController
import com.winlator.inputcontrols.GamepadState
import com.winlator.winhandler.WinHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber

/**
 * Lets a companion app press controller buttons for the player (macros such as "open menu, switch tab,
 * pick item"). Input goes through the same path as a real pad: it is merged into Player 1's state in
 * [WinHandler] and nothing touches the game or Wine processes.
 *
 * Security model:
 *  - callers are identified by the kernel uid of the Messenger message ([Message.sendingUid]);
 *  - a package must be allowed by the user once (notification with Allow / Deny); until then every
 *    request is answered with `not_allowed`;
 *  - only while a game is running ([CompanionEvents] session + active WinHandler);
 *  - one macro at a time, max [MAX_STEPS] steps, max [MAX_DURATION_MS] ms, max [MAX_MACROS_PER_MIN]
 *    macros per minute per app, steps shorter than [MIN_STEP_MS] are stretched;
 *  - a toast names the app whenever it starts sending input (at most every 15 s), and every macro is
 *    logged and published as a `companion_input` event.
 *
 * Protocol (Messenger, see docs/companion-events.md): what=1 RUN (bundle "json"), what=2 CANCEL,
 * what=3 STATUS, what=4 FOCUS, what=5 MOD (named command for the game's [CompanionMod]). Replies go to msg.replyTo with what=100 and bundle {id, status, error?}.
 */
object CompanionInput {
    const val MSG_RUN = 1
    const val MSG_CANCEL = 2
    const val MSG_STATUS = 3
    const val MSG_FOCUS = 4
    const val MSG_MOD = 5
    const val MSG_REPLY = 100

    private const val PREFS = "companion_input"
    private const val KEY_ALLOWED = "allowed"
    private const val KEY_DENIED = "denied"
    private const val CHANNEL = "companion_input"
    const val MAX_STEPS = 64
    const val MAX_DURATION_MS = 15_000L
    const val MIN_STEP_MS = 30L
    const val MAX_MACROS_PER_MIN = 20

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val main = Handler(Looper.getMainLooper())
    private var current: Job? = null
    private var currentPkg: String? = null
    private val history = HashMap<String, ArrayDeque<Long>>()
    private val lastToast = HashMap<String, Long>()

    fun isAllowed(ctx: Context, pkg: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_ALLOWED, emptySet())!!.contains(pkg)

    fun setAllowed(ctx: Context, pkg: String, allow: Boolean) {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val allowed = p.getStringSet(KEY_ALLOWED, emptySet())!!.toMutableSet()
        val denied = p.getStringSet(KEY_DENIED, emptySet())!!.toMutableSet()
        if (allow) { allowed += pkg; denied -= pkg } else { allowed -= pkg; denied += pkg }
        p.edit().putStringSet(KEY_ALLOWED, allowed).putStringSet(KEY_DENIED, denied).apply()
        Timber.tag("companion").i("Companion input for $pkg: ${if (allow) "allowed" else "denied"}")
    }

    private fun isDenied(ctx: Context, pkg: String) =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getStringSet(KEY_DENIED, emptySet())!!.contains(pkg)

    /** Handles one request; [reply] is called (possibly later, from another thread) with the outcome. */
    @Synchronized
    fun handle(ctx: Context, pkg: String, what: Int, json: String?, reply: (Bundle) -> Unit) {
        fun r(id: String?, status: String, error: String? = null) =
            reply(Bundle().apply { putString("id", id); putString("status", status); error?.let { putString("error", it) } })

        val macro = runCatching { json?.let { JSONObject(it) } }.getOrNull()
        val id = macro?.optString("id")
        when (what) {
            MSG_STATUS -> {
                return r(
                    id,
                    when {
                        !isAllowed(ctx, pkg) -> "not_allowed"
                        WinHandler.getActiveInstance() == null || !CompanionEvents.isGameRunning() -> "no_game"
                        current?.isActive == true -> "busy"
                        else -> "ready"
                    },
                )
            }
            MSG_CANCEL -> {
                if (currentPkg == pkg) current?.cancel()
                return r(id, "cancel_requested")
            }
            // Presses nothing, so it needs no permission: a companion hands the gamepad back after typing.
            MSG_FOCUS -> {
                CompanionLauncher.refocusGame(ctx)
                return r(id, "focused")
            }
            MSG_RUN, MSG_MOD -> Unit
            else -> return r(id, "failed", "unknown request $what")
        }
        if (!isAllowed(ctx, pkg)) {
            if (!isDenied(ctx, pkg)) askUser(ctx, pkg)
            return r(id, "not_allowed", "allow this app in GameNative's notification first")
        }
        val handler = WinHandler.getActiveInstance()
        if (handler == null || !CompanionEvents.isGameRunning()) return r(id, "no_game")
        if (macro == null) return r(id, "failed", "bad json")
        if (what == MSG_RUN && current?.isActive == true) return r(id, "busy")
        val now = System.currentTimeMillis()
        val h = history.getOrPut(pkg) { ArrayDeque() }
        while (h.isNotEmpty() && now - h.first() > 60_000) h.removeFirst()
        if (h.size >= MAX_MACROS_PER_MIN) return r(id, "rate_limited")
        if (what == MSG_MOD) {
            val mod = CompanionEvents.mod() ?: return r(id, "no_mod")
            val name = macro.optString("cmd")
            val arg = macro.optString("arg")
            if (!CompanionMod.valid(name, arg)) return r(id, "failed", "bad command")
            h.addLast(now)
            CompanionEvents.companionInput(pkg, id, macro.optString("label").ifEmpty { name }, 0)
            r(id, "started")
            scope.launch {
                val error = runCatching { mod.send(name, arg) }.getOrElse { it.message ?: "error" }
                Timber.tag("companion").i("Companion command $pkg $name $arg -> ${error ?: "done"}")
                r(id, if (error == null) "done" else "failed", error)
            }
            return
        }
        val steps = runCatching { parse(macro) }.getOrElse { return r(id, "failed", it.message) }
        h.addLast(now)

        indicate(ctx, pkg, macro.optString("label").ifEmpty { null })
        CompanionEvents.companionInput(pkg, id, macro.optString("label"), steps.size)
        r(id, "started")
        currentPkg = pkg
        current = play(steps, current, { WinHandler.getActiveInstance() === handler }, handler::setCompanionOverlay) { status, error ->
            Timber.tag("companion").i("Companion input $pkg id=$id -> $status")
            r(id, status, error)
        }
    }

    /**
     * Presses [steps] one after another. A cancelled [previous] macro still has to release its buttons; starting
     * before it has would let that release take this macro's first press with it.
     */
    internal fun play(
        steps: List<Step>,
        previous: Job?,
        gameRuns: () -> Boolean,
        setOverlay: (GamepadState?) -> Unit,
        finished: (status: String, error: String?) -> Unit,
    ): Job = scope.launch {
        val overlay = GamepadState()
        var status = "done"
        var error: String? = null
        try {
            previous?.join()
            for (s in steps) {
                if (!gameRuns()) { status = "failed"; error = "game ended"; break }
                s.apply(overlay)
                setOverlay(copy(overlay))
                if (s.waitMs > 0) delay(s.waitMs)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            status = "cancelled"
        } catch (e: Exception) {
            status = "failed"; error = e.message
        } finally {
            runCatching { setOverlay(null) }
            finished(status, error)
        }
    }

    fun stopAll() {
        current?.cancel()
    }

    // ------------------------------------------------------------------ macro format

    internal class Step(val apply: (GamepadState) -> Unit, val waitMs: Long)

    private val buttons = mapOf(
        "A" to ExternalController.IDX_BUTTON_A, "B" to ExternalController.IDX_BUTTON_B,
        "X" to ExternalController.IDX_BUTTON_X, "Y" to ExternalController.IDX_BUTTON_Y,
        "LB" to ExternalController.IDX_BUTTON_L1, "RB" to ExternalController.IDX_BUTTON_R1,
        "BACK" to ExternalController.IDX_BUTTON_SELECT, "SELECT" to ExternalController.IDX_BUTTON_SELECT,
        "START" to ExternalController.IDX_BUTTON_START,
        "L3" to ExternalController.IDX_BUTTON_L3, "R3" to ExternalController.IDX_BUTTON_R3,
    )
    private val dpad = mapOf("UP" to 0, "RIGHT" to 1, "DOWN" to 2, "LEFT" to 3)

    private fun set(state: GamepadState, name: String, down: Boolean) {
        val n = name.uppercase().removePrefix("DPAD_")
        when {
            n in buttons -> state.setPressed(buttons.getValue(n).toInt(), down)
            n in dpad -> state.dpad[dpad.getValue(n)] = down
            n == "LT" -> { state.triggerL = if (down) 1f else 0f; state.setPressed(ExternalController.IDX_BUTTON_L2.toInt(), down) }
            n == "RT" -> { state.triggerR = if (down) 1f else 0f; state.setPressed(ExternalController.IDX_BUTTON_R2.toInt(), down) }
            else -> throw IllegalArgumentException("unknown button $name")
        }
    }

    private fun names(o: JSONObject, key: String): List<String> {
        val v = o.opt(key) ?: return emptyList()
        if (v is JSONArray) return (0 until v.length()).map { v.getString(it) }
        return listOf(v.toString())
    }

    internal fun parse(macro: JSONObject): List<Step> {
        val arr = macro.getJSONArray("steps")
        val out = mutableListOf<Step>()
        var total = 0L
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            // bounded on both sides: a negative or huge time must not trick the length check below
            fun time(key: String) = o.optLong(key, 0).coerceIn(0, MAX_DURATION_MS + 1)
            fun ms(key: String, def: Long) = o.optLong(key, def).coerceIn(MIN_STEP_MS, MAX_DURATION_MS + 1)
            fun axis(key: String) = o.optDouble(key, 0.0).takeIf { it.isFinite() }?.toFloat()?.coerceIn(-1f, 1f) ?: 0f
            when {
                o.has("tap") -> {
                    val b = names(o, "tap"); b.forEach { set(GamepadState(), it, true) } // validate
                    val hold = ms("ms", 100); val gap = ms("gap", 80)
                    out += Step({ s -> b.forEach { set(s, it, true) } }, hold)
                    out += Step({ s -> b.forEach { set(s, it, false) } }, gap)
                    total += hold + gap
                }
                o.has("down") -> {
                    val b = names(o, "down"); b.forEach { set(GamepadState(), it, true) }
                    val w = time("ms"); out += Step({ s -> b.forEach { set(s, it, true) } }, w); total += w
                }
                o.has("up") -> {
                    val b = names(o, "up"); b.forEach { set(GamepadState(), it, false) }
                    val w = time("ms"); out += Step({ s -> b.forEach { set(s, it, false) } }, w); total += w
                }
                o.has("wait") -> { val w = ms("wait", 100); out += Step({}, w); total += w }
                o.has("stick") -> {
                    val right = o.getString("stick").uppercase().startsWith("R")
                    val x = axis("x")
                    val y = axis("y")
                    val w = time("ms")
                    out += Step({ s -> if (right) { s.thumbRX = x; s.thumbRY = y } else { s.thumbLX = x; s.thumbLY = y } }, w)
                    total += w
                }
                else -> throw IllegalArgumentException("step $i: expected tap/down/up/wait/stick")
            }
            if (out.size > MAX_STEPS * 2) throw IllegalArgumentException("too many steps (max $MAX_STEPS)")
        }
        if (arr.length() > MAX_STEPS) throw IllegalArgumentException("too many steps (max $MAX_STEPS)")
        if (total > MAX_DURATION_MS) throw IllegalArgumentException("macro too long (max $MAX_DURATION_MS ms)")
        return out
    }

    private fun copy(s: GamepadState) = GamepadState().also {
        it.buttons = s.buttons
        for (i in 0 until 4) it.dpad[i] = s.dpad[i]
        it.triggerL = s.triggerL; it.triggerR = s.triggerR
        it.thumbLX = s.thumbLX; it.thumbLY = s.thumbLY; it.thumbRX = s.thumbRX; it.thumbRY = s.thumbRY
    }

    // ------------------------------------------------------------------ user-visible parts

    private fun label(ctx: Context, pkg: String): String = runCatching {
        val pm = ctx.packageManager
        pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun indicate(ctx: Context, pkg: String, what: String?) {
        val now = System.currentTimeMillis()
        if (now - (lastToast[pkg] ?: 0L) < 15_000L) return
        lastToast[pkg] = now
        val text = "🎮 ${label(ctx, pkg)} is pressing buttons" + (what?.let { ": $it" } ?: "")
        main.post { SnackbarManager.show(text) }
    }

    private fun askUser(ctx: Context, pkg: String) {
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Companion input", NotificationManager.IMPORTANCE_HIGH))
        val name = label(ctx, pkg)
        fun action(allow: Boolean) = PendingIntent.getBroadcast(
            ctx, pkg.hashCode() * 2 + if (allow) 1 else 0,
            Intent(ctx, CompanionInputApprovalReceiver::class.java).putExtra("pkg", pkg).putExtra("allow", allow),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle("$name wants to control your game")
            .setContentText("Allow $name to press buttons and send commands in games you run in GameNative?")
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(
                    "$name ($pkg) asks to send gamepad button presses (macros) to the game you are playing. " +
                        "It works like pressing the buttons yourself. If you installed a companion mod in the game, " +
                        "it can also send commands to that mod. Do not allow it for online games with " +
                        "anti-cheat or rules against macros.",
                ),
            )
            .addAction(0, "Allow", action(true))
            .addAction(0, "Deny", action(false))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true) // asked again with every request until the user answers
            .build()
        runCatching { nm.notify(pkg.hashCode(), n) }
        main.post { SnackbarManager.show("$name wants to send input: see notifications") }
    }
}

class CompanionInputApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pkg = intent.getStringExtra("pkg") ?: return
        CompanionInput.setAllowed(context, pkg, intent.getBooleanExtra("allow", false))
        context.getSystemService(NotificationManager::class.java)?.cancel(pkg.hashCode())
    }
}

/** Bound service companions talk to; see [CompanionInput]. */
class CompanionInputService : Service() {
    private val messenger by lazy {
        Messenger(
            object : Handler(Looper.getMainLooper()) {
                override fun handleMessage(msg: Message) {
                    val replyTo = msg.replyTo
                    val pkgs = packageManager.getPackagesForUid(msg.sendingUid).orEmpty()
                    val pkg = pkgs.firstOrNull() ?: return
                    val json = msg.data?.getString("json")
                    val what = msg.what
                    CompanionInput.handle(applicationContext, pkg, what, json) { bundle ->
                        if (replyTo == null) return@handle
                        try {
                            replyTo.send(Message.obtain(null, CompanionInput.MSG_REPLY).apply { data = bundle })
                        } catch (e: RemoteException) {
                            Timber.tag("companion").w("reply to $pkg failed: $e")
                        }
                    }
                }
            },
        )
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder
}
