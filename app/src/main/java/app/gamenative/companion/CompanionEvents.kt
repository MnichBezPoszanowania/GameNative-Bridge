package app.gamenative.companion

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import app.gamenative.enums.PathType
import app.gamenative.powercontrol.metrics.FrameTimeRing
import app.gamenative.powercontrol.metrics.SystemMetricsSources
import app.gamenative.service.SteamAutoCloud
import app.gamenative.service.SteamService
import app.gamenative.utils.ContainerUtils
import app.gamenative.utils.FileUtils
import com.winlator.container.Container
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import timber.log.Timber
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Paths
import java.util.UUID
import java.util.stream.Collectors

/**
 * Publishes what GameNative already knows about the running game to companion apps
 * (second-screen helpers, trackers): game start/stop, achievement unlocks, Steam stats the game
 * stores through the Steam API, save-file changes, cloud-sync results and performance samples.
 *
 * Nothing here looks inside the game: every value comes from files the Steam layer writes anyway
 * (achievements.json and stats/ of the Goldberg save folder, the game's Steam Cloud save paths)
 * or from GameNative's own launch/exit flow and performance counters.
 *
 * Delivery (see docs/companion-events.md):
 *  - broadcast [ACTION_EVENT] sent explicitly to every installed app that declares a receiver for it;
 *  - ContentProvider `<applicationId>.companion` with `/state` and `/events?after=<seq>`.
 */
object CompanionEvents {
    const val ACTION_EVENT = "app.gamenative.companion.EVENT"
    const val EXTRA_JSON = "json"
    const val EXTRA_TYPE = "type"
    const val EXTRA_SEQ = "seq"
    const val PROTOCOL_VERSION = 1

    private const val MAX_EVENTS = 500
    private const val POLL_MS = 2_000L
    private const val PERF_EVERY_TICKS = 5 // 10 s
    private const val NO_FRAME_NS = 2_000_000_000L

    private val bootId: String = UUID.randomUUID().toString()
    private var appContext: Context? = null
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val lock = Any()
    private val events = ArrayDeque<JSONObject>()
    private var seq = 0L
    private var receivers: List<String> = emptyList()
    private var receiversCheckedAt = 0L

    @Volatile var enabled: Boolean = true

    /** Set by XServerScreen; read on the poll thread. */
    @Volatile var fpsProvider: (() -> Float)? = null

    private var session: Session? = null

    /** Achievements already earned, per game; the watcher reports them before [gameStarted] creates the session. */
    private var knownAchievements: Pair<Int, List<String>>? = null

    /** Cloud-save files of the current or last game: short path (as in save_changed) -> absolute path, mtime, size. */
    private val saveFiles = LinkedHashMap<String, Triple<String, Long, Long>>()
    private var saveFilesAppId: Int? = null

    private class Session(
        val containerId: String,
        val appId: Int?,
        val source: String,
        val name: String,
        val startedAt: Long,
    ) {
        var job: Job? = null
        val achievements = LinkedHashMap<String, JSONObject>()
        val stats = LinkedHashMap<String, Any>()
        val saves = HashMap<String, Pair<Long, Long>>() // path -> (mtime, size)
        var savesSeeded = false
        var lastSave: JSONObject? = null
        var lastPerf: JSONObject? = null
        var lastSync: JSONObject? = null
        var statsDirs: List<File> = emptyList()
        var statTypes: Map<String, String> = emptyMap()
        var saveRoots: List<Pair<File, String>> = emptyList() // dir + glob pattern
        @Volatile var mod: CompanionMod? = null
        var lastMod: JSONObject? = null

        /** Set once `game_stopped` is due: a poll still under way must not publish anything after it. */
        var closed = false
    }

    fun init(context: Context) {
        appContext = context.applicationContext
        Timber.tag("companion").i("CompanionEvents ready (boot=$bootId)")
    }

    // ---------------------------------------------------------------- public hooks

    fun gameStarted(context: Context, containerId: String, gameSource: String, container: Container?) {
        if (!enabled) return
        if (appContext == null) init(context)
        val appId = ContainerUtils.extractGameIdFromContainerId(containerId)
        val name = runCatching { ContainerUtils.resolveGameName(containerId) }.getOrDefault(containerId)
        val s = Session(containerId, appId, gameSource, name, System.currentTimeMillis())
        synchronized(lock) {
            session?.let { it.job?.cancel(); it.closed = true }
            session = s
            knownAchievements?.takeIf { it.first == appId }?.let { (_, names) -> addKnown(s, names) }
            // the previous game's files must not be offered as this game's
            if (saveFilesAppId != appId) { saveFiles.clear(); saveFilesAppId = null }
        }
        if (gameSource == "STEAM" && appId != null) {
            runCatching { prepareSteam(context, s, container) }
                .onFailure { Timber.tag("companion").w(it, "prepareSteam failed") }
        }
        if (gameSource == "STEAM" && appId != null) {
            s.mod = runCatching { CompanionMod.open(File(SteamService.getAppDirPath(appId))) }.getOrNull()
        }
        emit("game_started", s, JSONObject().put("startedAt", s.startedAt))
        s.job = scope.launch { pollLoop(s) }
        runCatching { CompanionLauncher.openFor(context, gameSource, appId) }
            .onFailure { Timber.tag("companion").w(it, "could not open the companion") }
    }

    fun isGameRunning(): Boolean = synchronized(lock) { session != null }

    /** The running game's companion mod, if the user installed one (see [CompanionMod]). */
    fun mod(): CompanionMod? = synchronized(lock) { session?.mod }

    /** Published so other companions and the user can see who sent input. */
    fun companionInput(pkg: String, id: String?, label: String?, steps: Int) {
        val s = synchronized(lock) { session }
        emit(
            "companion_input", s,
            JSONObject().put("package", pkg).putOpt("id", id).putOpt("label", label?.ifEmpty { null }).put("steps", steps),
        )
    }

    fun gameStopped(reason: String) {
        runCatching { CompanionInput.stopAll() }
        val s = synchronized(lock) { session.also { session = null } } ?: return
        s.job?.cancel()
        // one last look so a save written on the way out is not lost
        runCatching { pollSaves(s, emitChanges = true) }
        runCatching { pollStats(s, emitChanges = true) }
        synchronized(lock) { s.closed = true }
        emit(
            "game_stopped", s,
            JSONObject()
                .put("reason", reason)
                .put("startedAt", s.startedAt)
                .put("playedSec", (System.currentTimeMillis() - s.startedAt) / 1000),
        )
    }

    /** Achievements that were already earned when the game started. */
    fun achievementsKnown(appId: Int, names: Collection<String>) {
        synchronized(lock) {
            knownAchievements = appId to names.toList()
            session?.takeIf { it.appId == appId }?.let { addKnown(it, names) }
        }
    }

    private fun addKnown(s: Session, names: Collection<String>) {
        for (n in names) s.achievements.getOrPut(n) { JSONObject().put("name", n).put("earned", true) }
    }

    fun achievementUnlocked(appId: Int, apiName: String, displayName: String?, iconUrl: String?, unlockTime: Long?) {
        if (!enabled) return
        val s = sessionFor(appId)
        val a = JSONObject()
            .put("name", apiName)
            .put("displayName", displayName ?: apiName)
            .putOpt("icon", iconUrl)
            .put("unlockTime", unlockTime?.takeIf { it > 0 } ?: (System.currentTimeMillis() / 1000))
        if (s != null) synchronized(lock) { s.achievements[apiName] = JSONObject(a.toString()).put("earned", true) }
        emit("achievement_unlocked", s, a, appIdOverride = appId)
    }

    fun cloudSync(appId: Int, phase: String, result: String, detail: String? = null) {
        if (!enabled) return
        val s = sessionFor(appId)
        val d = JSONObject().put("phase", phase).put("result", result).putOpt("detail", detail)
        if (s != null) synchronized(lock) { s.lastSync = d }
        emit("cloud_sync", s, d, appIdOverride = appId)
    }

    // ---------------------------------------------------------------- provider access

    fun stateJson(): JSONObject = synchronized(lock) {
        val s = session
        JSONObject()
            .put("v", PROTOCOL_VERSION)
            .put("boot", bootId)
            .put("source", appContext?.packageName)
            .put("seq", seq)
            .put("running", s != null)
            .apply {
                if (s != null) {
                    put(
                        "game",
                        JSONObject()
                            .putOpt("appId", s.appId)
                            .put("containerId", s.containerId)
                            .put("store", s.source)
                            .put("name", s.name)
                            .put("startedAt", s.startedAt)
                            .put("achievements", JSONArray(s.achievements.values.map { JSONObject(it.toString()) }))
                            .put("stats", JSONObject(s.stats as Map<*, *>))
                            .putOpt("lastSave", s.lastSave)
                            .putOpt("lastSync", s.lastSync)
                            .putOpt("perf", s.lastPerf)
                            .putOpt("mod", s.lastMod),
                    )
                }
            }
    }

    /** Save files companions may read (read-only, see CompanionEventsProvider): (short, mtime, size). */
    fun saveFileList(): Pair<Int?, List<Triple<String, Long, Long>>> = synchronized(lock) {
        saveFilesAppId to saveFiles.map { (k, v) -> Triple(k, v.second, v.third) }
    }

    /** Only files the save watcher found for the game; anything else is refused. */
    fun saveFile(short: String): File? = synchronized(lock) { saveFiles[short]?.first }?.let { File(it) }?.takeIf { it.isFile }

    fun eventsAfter(after: Long): List<Pair<Long, String>> = synchronized(lock) {
        events.filter { it.getLong("seq") > after }.map { it.getLong("seq") to it.toString() }
    }

    // ---------------------------------------------------------------- internals

    private fun sessionFor(appId: Int): Session? = synchronized(lock) { session?.takeIf { it.appId == appId } }

    private fun prepareSteam(context: Context, s: Session, container: Container?) {
        val appId = s.appId ?: return
        s.statsDirs = SteamService.getGseSaveDirs(context, appId).map { File(it, "stats") }
        SteamService.findSteamSettingsDir(context, appId)?.let { dir ->
            val f = File(dir, "stats.json")
            if (f.isFile) {
                val arr = JSONArray(f.readText())
                s.statTypes = (0 until arr.length()).mapNotNull { i ->
                    val o = arr.optJSONObject(i) ?: return@mapNotNull null
                    o.optString("name").takeIf { it.isNotEmpty() }?.let { it.lowercase() to o.optString("type", "int") }
                }.toMap()
            }
        }
        val accountId = SteamService.userSteamId?.accountID
            ?: app.gamenative.PrefManager.steamUserAccountId.toLong().takeIf { it != 0L }
        val c = container ?: runCatching { ContainerUtils.getContainer(context, s.containerId) }.getOrNull()
        val roots = mutableListOf<Pair<File, String>>()
        if (c != null && accountId != null) {
            val patterns = SteamService.getAppInfoOf(appId)?.ufs?.saveFilePatterns.orEmpty()
                .filter { it.root.isWindows }
            for (p in patterns) {
                val rootDir = p.root.toAbsPath(c, appId, accountId)
                val rel = SteamAutoCloud.resolveLocalRelativePath(rootDir, p.substitutedPath)
                roots += File(Paths.get(rootDir, rel).toString()) to p.pattern
            }
            if (patterns.isEmpty()) {
                roots += File(PathType.SteamUserData.toAbsPath(c, appId, accountId)) to "*"
            }
        }
        s.saveRoots = roots
        Timber.tag("companion").i(
            "Session ${s.name}: statsDirs=${s.statsDirs}, statTypes=${s.statTypes.keys}, saveRoots=${roots.map { "${it.first}|${it.second}" }}",
        )
    }

    private suspend fun pollLoop(s: Session) {
        var tick = 0
        while (scope.isActive && synchronized(lock) { session === s }) {
            runCatching { pollStats(s, emitChanges = tick > 0) }
            runCatching { pollSaves(s, emitChanges = true) }
            runCatching { pollMod(s) }
            if (tick % PERF_EVERY_TICKS == 0) runCatching { samplePerf(s) }
            tick++
            delay(POLL_MS)
        }
    }

    /** `mod_state` when the mod's data changed; empty data when the mod stopped answering. */
    private fun pollMod(s: Session) {
        val mod = s.mod ?: return
        val now = mod.state()?.apply { remove("t"); remove("ack") }
        val before = synchronized(lock) { s.lastMod.also { s.lastMod = now } }
        if (now?.toString() != before?.toString()) emit("mod_state", s, now?.let { JSONObject(it.toString()) } ?: JSONObject())
    }

    private fun pollStats(s: Session, emitChanges: Boolean) {
        for (dir in s.statsDirs) {
            val files = dir.listFiles() ?: continue
            for (f in files) {
                if (!f.isFile) continue
                val bytes = runCatching { f.readBytes() }.getOrNull() ?: continue
                if (bytes.size < 4) continue
                val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
                val type = s.statTypes[f.name.lowercase()] ?: "int"
                val value: Any = if (type.contains("float", true) || type.contains("avg", true)) {
                    // JSON has no NaN or infinity: one such value would make the whole state unreadable
                    bb.float.toDouble().takeIf { it.isFinite() } ?: continue
                } else {
                    bb.int
                }
                val prev = synchronized(lock) { s.stats.put(f.name, value) }
                if (prev != value && (emitChanges || prev != null)) {
                    emit(
                        "stat_changed", s,
                        JSONObject().put("name", f.name).put("type", type).put("value", value).putOpt("previous", prev),
                    )
                }
            }
        }
    }

    private fun pollSaves(s: Session, emitChanges: Boolean) {
        if (s.saveRoots.isEmpty()) return
        val now = HashMap<String, Pair<Long, Long>>()
        for ((dir, pattern) in s.saveRoots) {
            if (!dir.isDirectory) continue
            val paths = FileUtils.findFilesRecursive(dir.toPath(), pattern, maxDepth = 5)
                .collect(Collectors.toList())
            for (p in paths) {
                val f = p.toFile()
                if (f.isFile) now[f.absolutePath] = f.lastModified() to f.length()
            }
        }
        val changed = JSONArray()
        synchronized(lock) {
            if (s.closed) return
            for ((path, v) in now) {
                if (s.saves[path] != v) {
                    if (s.savesSeeded) {
                        changed.put(
                            JSONObject().put("file", shortPath(path)).put("mtime", v.first).put("size", v.second)
                                .put("created", !s.saves.containsKey(path)),
                        )
                    }
                }
            }
            val removed = s.saves.keys - now.keys
            if (s.savesSeeded) for (r in removed) changed.put(JSONObject().put("file", shortPath(r)).put("deleted", true))
            s.saves.clear()
            s.saves.putAll(now)
            s.savesSeeded = true
            saveFiles.clear()
            for ((path, v) in now) saveFiles[shortPath(path)] = Triple(path, v.first, v.second)
            saveFilesAppId = s.appId
        }
        if (changed.length() > 0 && emitChanges) {
            val d = JSONObject().put("files", changed)
            synchronized(lock) { s.lastSave = JSONObject(d.toString()).put("ts", System.currentTimeMillis()) }
            emit("save_changed", s, d)
        }
    }

    private fun shortPath(path: String): String {
        val i = path.indexOf("/drive_c/")
        if (i >= 0) return "C:" + path.substring(i + 8)
        val j = path.indexOf("/steamapps/common/")
        if (j >= 0) return path.substring(j + 18)
        return path
    }

    private fun samplePerf(s: Session) {
        val ctx = appContext ?: return
        // The counter behind fpsProvider moves only when a frame arrives, so a hung game would keep its last value.
        val stopped = FrameTimeRing.isRecording() &&
            FrameTimeRing.copySince(System.nanoTime() - NO_FRAME_NS, LongArray(FrameTimeRing.capacity())) == 0
        val fps = if (stopped) 0f else fpsProvider?.invoke()?.takeIf { it > 0f }
        val cpu = runCatching { SystemMetricsSources.readTemperatureC(SystemMetricsSources.cpuTempPaths()) }.getOrNull()
        val gpu = runCatching { SystemMetricsSources.readTemperatureC(SystemMetricsSources.gpuTempPaths()) }.getOrNull()
        val battery = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val batTemp = battery?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
            ?.takeIf { it != Int.MIN_VALUE }?.let { it / 10.0 }
        val level = battery?.let {
            val l = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val sc = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (l >= 0 && sc > 0) l * 100 / sc else null
        }
        val d = JSONObject()
            .putOpt("fps", fps?.let { Math.round(it * 10) / 10.0 })
            .putOpt("cpuTempC", cpu)
            .putOpt("gpuTempC", gpu)
            .putOpt("batteryTempC", batTemp)
            .putOpt("batteryPct", level)
        synchronized(lock) { s.lastPerf = JSONObject(d.toString()).put("ts", System.currentTimeMillis()) }
        emit("perf", s, d)
    }

    private fun emit(type: String, s: Session?, data: JSONObject, appIdOverride: Int? = null) {
        val ev: JSONObject
        synchronized(lock) {
            if (s?.closed == true && type != "game_stopped") return
            seq++
            ev = JSONObject()
                .put("v", PROTOCOL_VERSION)
                .put("seq", seq)
                .put("boot", bootId)
                .put("ts", System.currentTimeMillis())
                .put("type", type)
                .putOpt("appId", s?.appId ?: appIdOverride)
                .putOpt("name", s?.name)
                .putOpt("store", s?.source)
                .put("data", data)
            events.addLast(ev)
            while (events.size > MAX_EVENTS) events.removeFirst()
        }
        Timber.tag("companion").i("event %s", ev)
        deliver(ev)
    }

    private fun deliver(ev: JSONObject) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        if (now - receiversCheckedAt > 30_000L) {
            receivers = runCatching {
                val probe = Intent(ACTION_EVENT)
                val list = if (Build.VERSION.SDK_INT >= 33) {
                    ctx.packageManager.queryBroadcastReceivers(probe, PackageManager.ResolveInfoFlags.of(0))
                } else {
                    @Suppress("DEPRECATION") ctx.packageManager.queryBroadcastReceivers(probe, 0)
                }
                list.map { it.activityInfo.packageName }.distinct().filter { it != ctx.packageName }
            }.getOrDefault(emptyList())
            receiversCheckedAt = now
        }
        val json = ev.toString()
        for (pkg in receivers) {
            runCatching {
                ctx.sendBroadcast(
                    Intent(ACTION_EVENT)
                        .setPackage(pkg)
                        .addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                        .putExtra(EXTRA_JSON, json)
                        .putExtra(EXTRA_TYPE, ev.getString("type"))
                        .putExtra(EXTRA_SEQ, ev.getLong("seq")),
                )
            }.onFailure { Timber.tag("companion").w(it, "broadcast to $pkg failed") }
        }
    }
}
