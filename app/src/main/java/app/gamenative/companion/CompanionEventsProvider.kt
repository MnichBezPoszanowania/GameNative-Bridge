package app.gamenative.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import java.io.FileNotFoundException
import org.json.JSONObject

/**
 * Read-only view of [CompanionEvents] for companion apps.
 *
 *  content://<applicationId>.companion/state            -> 1 row: (seq, json)  current game snapshot
 *  content://<applicationId>.companion/events?after=N   -> rows: (seq, json)   buffered events with seq > N
 *  content://<applicationId>.companion/saves            -> rows: (mtime, json) the game's Steam Cloud save files
 *  content://<applicationId>.companion/save?file=F      -> openFile, read-only: one of those files (F = its "file")
 *
 * Save files are only the ones GameNative's save watcher found for the current/last game (its Steam Cloud
 * patterns), so a companion can follow progress even when the game is installed in private storage.
 *
 * The buffer lives in memory (last 500 events) and is reset when GameNative's process restarts;
 * the `boot` field in every JSON tells a reader when that happened.
 */
class CompanionEventsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? {
        if (!CompanionEvents.enabled) return MatrixCursor(COLUMNS)
        val cursor = MatrixCursor(COLUMNS)
        when (uri.lastPathSegment) {
            "state" -> {
                val state = CompanionEvents.stateJson()
                cursor.addRow(arrayOf<Any>(state.getLong("seq"), state.toString()))
            }
            "events" -> {
                val after = uri.getQueryParameter("after")?.toLongOrNull() ?: 0L
                for ((seq, json) in CompanionEvents.eventsAfter(after)) cursor.addRow(arrayOf<Any>(seq, json))
            }
            "saves" -> {
                val (appId, files) = CompanionEvents.saveFileList()
                for ((file, mtime, size) in files) {
                    cursor.addRow(arrayOf<Any>(mtime, JSONObject().putOpt("appId", appId).put("file", file).put("mtime", mtime).put("size", size).toString()))
                }
            }
            else -> return null
        }
        return cursor
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor? {
        if (mode != "r") throw SecurityException("save files are read-only")
        if (!CompanionEvents.enabled || uri.lastPathSegment != "save") throw FileNotFoundException(uri.toString())
        val name = uri.getQueryParameter("file") ?: throw FileNotFoundException("missing file")
        val f = CompanionEvents.saveFile(name) ?: throw FileNotFoundException(name)
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun getType(uri: Uri): String = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        val COLUMNS = arrayOf("seq", "json")
    }
}
