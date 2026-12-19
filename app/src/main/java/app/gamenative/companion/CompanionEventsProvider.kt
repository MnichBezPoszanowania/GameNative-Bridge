package app.gamenative.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * Read-only view of [CompanionEvents] for companion apps.
 *
 *  content://<applicationId>.companion/state            -> 1 row: (seq, json)  current game snapshot
 *  content://<applicationId>.companion/events?after=N   -> rows: (seq, json)   buffered events with seq > N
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
            else -> return null
        }
        return cursor
    }

    override fun getType(uri: Uri): String = "application/json"
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        val COLUMNS = arrayOf("seq", "json")
    }
}
