package app.gamenative.companion

import android.app.ActivityManager
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import timber.log.Timber

/**
 * Opens the companion app made for a game on the second screen when that game starts.
 *
 * A companion opts in with an activity that handles [ACTION_OPEN] and lists its games in
 * [META_GAMES], e.g. "STEAM:480". GameNative is in the foreground at that moment, so neither
 * app needs the overlay permission. Devices with one screen are left alone.
 */
object CompanionLauncher {
    const val ACTION_OPEN = "app.gamenative.companion.OPEN"
    const val META_GAMES = "app.gamenative.companion.games"

    private const val REFOCUS_DELAY_MS = 1_000L

    fun openFor(context: Context, gameSource: String, appId: Int?) {
        if (appId == null) return
        val ctx = context.applicationContext
        val screen = secondScreen(ctx) ?: return
        val companion = find(ctx, "$gameSource:$appId") ?: return

        val intent = Intent(ACTION_OPEN)
            .setComponent(companion)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(screen.displayId)
        ctx.startActivity(intent, options.toBundle())
        Timber.tag("companion").i("Opened ${companion.packageName} on display ${screen.displayId}")

        // The newly opened app takes input focus, and gamepad input follows it. Give it back to the game.
        Handler(Looper.getMainLooper()).postDelayed({ refocusGame(ctx) }, REFOCUS_DELAY_MS)
    }

    private fun secondScreen(ctx: Context): Display? =
        ctx.getSystemService(DisplayManager::class.java)
            .getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            .firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }

    private fun find(ctx: Context, game: String): ComponentName? {
        val probe = Intent(ACTION_OPEN)
        val matches: List<ResolveInfo> = if (Build.VERSION.SDK_INT >= 33) {
            ctx.packageManager.queryIntentActivities(
                probe,
                PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            ctx.packageManager.queryIntentActivities(probe, PackageManager.GET_META_DATA)
        }
        return matches.map { it.activityInfo }
            .firstOrNull { handles(it.metaData?.getString(META_GAMES), game) }
            ?.let { ComponentName(it.packageName, it.name) }
    }

    internal fun handles(games: String?, game: String): Boolean =
        games?.split(',')?.any { it.trim().equals(game, ignoreCase = true) } == true

    /** moveToFront keeps the activity resumed; starting it again would pause it and suspend the game. */
    internal fun refocusGame(ctx: Context) {
        if (!CompanionEvents.isGameRunning()) return
        runCatching {
            ctx.getSystemService(ActivityManager::class.java).appTasks.firstOrNull()?.moveToFront()
        }.onFailure { Timber.tag("companion").w(it, "refocus failed") }
    }
}
