package dev.wonderdesk.memories

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.os.BatteryManager
import android.os.Binder
import android.os.PowerManager
import android.os.Process
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import dev.wonderdesk.shared.prefs
import java.util.concurrent.TimeUnit

/**
 * Text found in photos (signs, receipts, screenshots, notes), read on the phone so search can find it. Nothing leaves the
 * phone: the reader is built into the app. Photos are read a few at a time while Memories is open, and never on low battery
 * or in battery saver. Other Wonderdesk apps (Beacon) can search it through [PhotoTextProvider].
 */
object PhotoText {
    class Db(c: Context) : SQLiteOpenHelper(c, "phototext.db", null, 1) {
        override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE text(id INTEGER PRIMARY KEY, path TEXT, name TEXT, mtime INTEGER, body TEXT)") }
        override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) { db.execSQL("DROP TABLE IF EXISTS text"); onCreate(db) }
    }
    @Volatile private var db: Db? = null
    fun db(c: Context): Db = db ?: synchronized(this) { db ?: Db(c.applicationContext).also { db = it } }

    /** Live progress for the settings row. */
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    /** Bumped when new text arrives so an open search can refresh. */
    var version by mutableIntStateOf(0)

    fun enabled(c: Context) = c.prefs("memories").getBoolean("readText", true)

    /** Ids of photos whose text contains every word of [q]. */
    fun search(c: Context, q: String, limit: Int = 2000): Set<Long> = runCatching {
        val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptySet()
        val where = words.joinToString(" AND ") { "body LIKE ?" }
        db(c).readableDatabase.rawQuery("SELECT id FROM text WHERE $where LIMIT $limit", words.map { "%$it%" }.toTypedArray()).use { cur ->
            buildSet { while (cur.moveToNext()) add(cur.getLong(0)) }
        }
    }.getOrDefault(emptySet())

    fun textOf(c: Context, id: Long): String? = runCatching {
        db(c).readableDatabase.rawQuery("SELECT body FROM text WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    data class Hit(val path: String, val name: String, val snippet: String)
    fun hits(c: Context, q: String, limit: Int): List<Hit> = runCatching {
        val words = q.trim().lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        if (words.isEmpty()) return emptyList()
        val where = words.joinToString(" AND ") { "body LIKE ?" }
        db(c).readableDatabase.rawQuery("SELECT path, name, body FROM text WHERE $where ORDER BY mtime DESC LIMIT $limit", words.map { "%$it%" }.toTypedArray()).use { cur ->
            buildList { while (cur.moveToNext()) add(Hit(cur.getString(0), cur.getString(1), snippet(cur.getString(2), words.first()))) }
        }
    }.getOrDefault(emptyList())

    private fun snippet(body: String, word: String): String {
        val flat = body.replace('\n', ' ')
        val i = flat.lowercase().indexOf(word).coerceAtLeast(0)
        var from = (i - 40).coerceAtLeast(0)
        if (from > 0) flat.indexOf(' ', from).let { if (it in from until i) from = it + 1 }
        return (if (from > 0) "…" else "") + flat.substring(from, (from + 110).coerceAtMost(flat.length)).trim()
    }

    private fun okToWork(c: Context): Boolean {
        val pm = c.getSystemService(PowerManager::class.java)
        if (pm?.isPowerSaveMode == true) return false
        val bm = c.getSystemService(BatteryManager::class.java) ?: return true
        return bm.isCharging || bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) >= 30
    }

    @Volatile private var worker: Thread? = null

    /** Reads photos that haven't been read yet, newest first. Stops by itself; safe to call often. */
    fun scan(c: Context, photos: List<Photo>) {
        if (!enabled(c) || worker?.isAlive == true) return
        val app = c.applicationContext
        val pics = photos.filter { !it.video && !it.mime.contains("gif") }
        worker = Thread {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            val d = db(app).writableDatabase
            val seen = HashMap<Long, Long>()
            d.rawQuery("SELECT id, mtime FROM text", null).use { while (it.moveToNext()) seen[it.getLong(0)] = it.getLong(1) }
            // Forget photos that are gone.
            val ids = pics.mapTo(HashSet()) { it.id }
            seen.keys.filter { it !in ids }.chunked(500).forEach { gone -> d.delete("text", "id IN (${gone.joinToString(",")})", null) }
            val todo = pics.filter { seen[it.id] != it.taken }
            total = pics.size; done = pics.size - todo.size
            if (todo.isEmpty()) return@Thread
            running = true
            val reader = runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull() ?: run { running = false; return@Thread }
            try {
                var n = 0
                for (p in todo) {
                    if (!enabled(app) || !okToWork(app)) break
                    val body = runCatching {
                        val bmp = Gallery.load(app, p.uri, 1600) ?: return@runCatching ""
                        try { Tasks.await(reader.process(InputImage.fromBitmap(bmp, 0)), 30, TimeUnit.SECONDS).text } finally { bmp.recycle() }
                    }.getOrDefault("")
                    d.insertWithOnConflict("text", null, ContentValues().apply {
                        put("id", p.id); put("path", p.path); put("name", p.name); put("mtime", p.taken); put("body", body)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                    done++
                    if (++n % 10 == 0) version++
                    Thread.sleep(40) // leave room for the rest of the phone
                }
            } finally { runCatching { reader.close() }; running = false; version++ }
        }.apply { isDaemon = true; name = "photo-text"; start() }
    }

    fun clear(c: Context) { runCatching { db(c).writableDatabase.delete("text", null, null) }; done = 0; version++ }
}

/** Lets other Wonderdesk apps (Beacon) find text in photos: content://dev.wonderdesk.memories.text?q=… */
class PhotoTextProvider : ContentProvider() {
    override fun onCreate() = true
    private fun allowed(): Boolean {
        val uid = Binder.getCallingUid()
        if (uid == Process.myUid() || uid == Process.SHELL_UID) return true
        return context?.packageManager?.getPackagesForUid(uid).orEmpty().any { it.startsWith("dev.wonderdesk.") }
    }
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? {
        if (!allowed()) return null
        val q = selection ?: uri.getQueryParameter("q") ?: return null
        val limit = uri.getQueryParameter("limit")?.toIntOrNull()?.coerceIn(1, 100) ?: 20
        val out = MatrixCursor(arrayOf("path", "name", "snippet"))
        PhotoText.hits(context!!, q, limit).forEach { out.addRow(arrayOf(it.path, it.name, it.snippet)) }
        return out
    }
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<out String>?) = 0
}
