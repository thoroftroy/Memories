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
    class Db(c: Context) : SQLiteOpenHelper(c, "phototext.db", null, 2) {
        override fun onCreate(db: SQLiteDatabase) { db.execSQL("CREATE TABLE text(id INTEGER PRIMARY KEY, path TEXT, name TEXT, mtime INTEGER, body TEXT, boxes TEXT, reader INTEGER DEFAULT 0)") }
        // What was read before stays searchable while every photo is read again, better and with the place of each word.
        override fun onUpgrade(db: SQLiteDatabase, o: Int, n: Int) { if (o < 2) { db.execSQL("ALTER TABLE text ADD COLUMN boxes TEXT"); db.execSQL("ALTER TABLE text ADD COLUMN reader INTEGER DEFAULT 0") } }
    }
    @Volatile private var db: Db? = null
    fun db(c: Context): Db = db ?: synchronized(this) { db ?: Db(c.applicationContext).also { db = it } }

    /** Live progress for the settings row. */
    var done by mutableIntStateOf(0)
    var total by mutableIntStateOf(0)
    var running by mutableStateOf(false)
    /** Bumped when new text arrives so an open search can refresh. */
    var version by mutableIntStateOf(0)
    /** The photo being read now, and why reading is on hold when it is. */
    var reading by mutableStateOf("")
    var paused by mutableStateOf<String?>(null)
    /** Raised when photos are read in a better way, so they are all read again. */
    private const val READER = 2

    fun enabled(c: Context) = c.prefs("memories").getBoolean("readText", true)

    /** One word found in a photo and where it is, as parts (0 to 1) of the picture's width and height. */
    data class Word(val text: String, val l: Float, val t: Float, val r: Float, val b: Float)
    private class Entry(val id: Long, val path: String, val name: String, val mtime: Long, val body: String) { val words = TextMatch.words(body).distinct(); val flat = TextMatch.plain(body).replace('\n', ' ') }
    @Volatile private var index: Pair<Int, List<Entry>>? = null

    /** Everything that was read, kept in memory while searching so each letter typed answers at once. */
    private fun entries(c: Context): List<Entry> {
        val v = version
        index?.let { if (it.first == v) return it.second }
        val list = ArrayList<Entry>()
        db(c).readableDatabase.rawQuery("SELECT id, path, name, mtime, body FROM text WHERE body <> ''", null).use { while (it.moveToNext()) list += Entry(it.getLong(0), it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getLong(3), it.getString(4).orEmpty()) }
        index = v to list
        return list
    }

    data class Found(val score: Int, val snippet: String)

    /**
     * Photos that have every searched word, in the text read from them or in [other] (the photo's name, album and date), best first by
     * score. Photos matched by [other] alone are left out: the caller finds those itself.
     */
    fun search(c: Context, q: String, other: (Long) -> String = { "" }): Map<Long, Found> = runCatching {
        val qs = TextMatch.words(q); if (qs.isEmpty() || q.trim().length < 2) return emptyMap()
        val phrase = TextMatch.plain(q).trim()
        val out = HashMap<Long, Found>()
        for (e in entries(c)) {
            var total = 0; var inText = false; var about: List<String>? = null; var first: String? = null; var ok = true
            for (w in qs) {
                var best = 0; var hit = ""
                for (x in e.words) { val s = TextMatch.score(w, x); if (s > best) { best = s; hit = x; if (s == 4) break } }
                if (best > 0) { inText = true; total += best * best; if (first == null) first = hit; continue }
                val a = about ?: TextMatch.words(other(e.id)).also { about = it }
                if (a.any { it.startsWith(w) }) total += 2 else { ok = false; break }
            }
            if (ok && inText) out[e.id] = Found(total + if (qs.size > 1 && e.flat.contains(phrase)) 40 else 0, snippet(e.body, first!!))
        }
        out
    }.getOrDefault(emptyMap())

    /** Where the searched words are in one photo. */
    fun places(c: Context, id: Long, q: String): List<Word> = runCatching {
        val qs = TextMatch.words(q); if (qs.isEmpty()) return emptyList()
        val raw = db(c).readableDatabase.rawQuery("SELECT boxes FROM text WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null } ?: return emptyList()
        val a = org.json.JSONArray(raw)
        val all = (0 until a.length() step 5).map { i -> Word(a.getString(i), a.getDouble(i + 1).toFloat(), a.getDouble(i + 2).toFloat(), a.getDouble(i + 3).toFloat(), a.getDouble(i + 4).toFloat()) }
        // Like the search: near matches only count when the word isn't there exactly.
        qs.flatMap { w ->
            val scored = all.map { it to (TextMatch.words(it.text).maxOfOrNull { x -> TextMatch.score(w, x) } ?: 0) }.filter { it.second > 0 }
            val top = scored.maxOfOrNull { it.second } ?: 0
            scored.filter { if (top >= 2) it.second >= 2 else true }.map { it.first }
        }.distinct()
    }.getOrDefault(emptyList())

    fun textOf(c: Context, id: Long): String? = runCatching {
        db(c).readableDatabase.rawQuery("SELECT body FROM text WHERE id=?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull()?.takeIf { it.isNotBlank() }

    data class Hit(val path: String, val name: String, val snippet: String)
    fun hits(c: Context, q: String, limit: Int): List<Hit> = runCatching {
        val found = search(c, q); val by = entries(c).associateBy { it.id }
        found.entries.sortedWith(compareByDescending<Map.Entry<Long, Found>> { it.value.score }.thenByDescending { by[it.key]?.mtime ?: 0L }).take(limit)
            .mapNotNull { (id, f) -> by[id]?.let { Hit(it.path, it.name, f.snippet) } }
    }.getOrDefault(emptyList())

    private fun snippet(body: String, word: String): String {
        val flat = body.replace('\n', ' ')
        val i = flat.lowercase().indexOf(word).let { if (it >= 0) it else TextMatch.plain(flat).indexOf(word) }.coerceIn(0, flat.length)
        var from = (i - 14).coerceAtLeast(0)
        if (from > 0) flat.indexOf(' ', from).let { if (it in from until i) from = it + 1 }
        return (if (from > 0) "…" else "") + flat.substring(from, (from + 110).coerceAtMost(flat.length)).trim()
    }

    /** Why reading has to wait, or null when it can go on. */
    private fun hold(c: Context): String? {
        val bm = c.getSystemService(BatteryManager::class.java)
        if (bm?.isCharging == true) return null
        if (c.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true) return "Battery Saver is on"
        val left = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: return null
        return if (left in 0..29) "the battery is at $left%" else null
    }

    /**
     * Reads a picture whole, then, when it is big, again in four overlapping parts at full size: small print disappears when a
     * 12 megapixel photo is shrunk to fit the reader. Words are kept with their place.
     */
    private fun read(c: Context, reader: com.google.mlkit.vision.text.TextRecognizer, uri: Uri): Pair<String, String>? {
        val bmp = Gallery.load(c, uri, 2600) ?: return null
        try {
            val w = bmp.width.toFloat(); val h = bmp.height.toFloat()
            val words = ArrayList<Word>(); val lines = ArrayList<Pair<String, android.graphics.RectF>>()
            fun pass(part: android.graphics.Bitmap, dx: Float, dy: Float, k: Float, again: Boolean) {
                val found = Tasks.await(reader.process(InputImage.fromBitmap(part, 0)), 30, TimeUnit.SECONDS)
                for (block in found.textBlocks) for (line in block.lines) {
                    val lb = line.boundingBox ?: continue
                    val at = android.graphics.RectF(dx + lb.left * k, dy + lb.top * k, dx + lb.right * k, dy + lb.bottom * k)
                    if (again) {
                        // The same line from the other pass: keep whichever read more of it.
                        val same = lines.indices.filter { i -> val o = lines[i].second; val x = minOf(o.right, at.right) - maxOf(o.left, at.left); val y = minOf(o.bottom, at.bottom) - maxOf(o.top, at.top)
                            x > 0 && y > minOf(o.height(), at.height()) * .5f && x > minOf(o.width(), at.width()) * .5f }
                        if (same.sumOf { lines[it].first.length } >= line.text.length) continue
                        for (i in same.sortedDescending()) { val o = lines.removeAt(i).second; words.removeAll { (it.l + it.r) / 2 * w in o.left..o.right && (it.t + it.b) / 2 * h in o.top..o.bottom } }
                    }
                    lines += line.text to at
                    for (e in line.elements) { val b = e.boundingBox ?: continue
                        words += Word(e.text, (dx + b.left * k) / w, (dy + b.top * k) / h, (dx + b.right * k) / w, (dy + b.bottom * k) / h) }
                }
            }
            val long = maxOf(bmp.width, bmp.height)
            if (long <= 2200) pass(bmp, 0f, 0f, 1f, false) else {
                val k = long / 2000f
                val small = android.graphics.Bitmap.createScaledBitmap(bmp, (bmp.width / k).toInt().coerceAtLeast(32), (bmp.height / k).toInt().coerceAtLeast(32), true)
                try { pass(small, 0f, 0f, k, false) } finally { if (small !== bmp) small.recycle() }
                val pw = (bmp.width * .56f).toInt(); val ph = (bmp.height * .56f).toInt()
                for (x in intArrayOf(0, bmp.width - pw)) for (y in intArrayOf(0, bmp.height - ph)) {
                    val part = android.graphics.Bitmap.createBitmap(bmp, x, y, pw, ph)
                    try { pass(part, x.toFloat(), y.toFloat(), 1f, true) } finally { if (part !== bmp) part.recycle() }
                }
            }
            val body = lines.sortedWith(compareBy({ (it.second.top / (h / 60f)).toInt() }, { it.second.left })).joinToString("\n") { it.first }
            val boxes = org.json.JSONArray(); fun p(v: Float) = Math.round(v * 10000) / 10000.0
            for (x in words) boxes.put(x.text).put(p(x.l)).put(p(x.t)).put(p(x.r)).put(p(x.b))
            return body to boxes.toString()
        } finally { bmp.recycle() }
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
            val old = HashSet<Long>()
            d.rawQuery("SELECT id, mtime, reader FROM text", null).use { while (it.moveToNext()) { seen[it.getLong(0)] = it.getLong(1); if (it.getInt(2) < READER) old += it.getLong(0) } }
            // Forget photos that are gone.
            val ids = pics.mapTo(HashSet()) { it.id }
            seen.keys.filter { it !in ids }.chunked(500).forEach { gone -> d.delete("text", "id IN (${gone.joinToString(",")})", null) }
            // Photos never read come first, then the ones read by an older, weaker reader.
            val todo = pics.filter { seen[it.id] != it.taken }.let { fresh -> fresh + pics.filter { it.id in old && seen[it.id] == it.taken } }
            total = pics.size; done = pics.size - todo.size
            if (todo.isEmpty()) { paused = null; return@Thread }
            PhotoTextJob.plan(app)
            paused = hold(app); if (paused != null) return@Thread
            running = true
            val reader = runCatching { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }.getOrNull() ?: run { running = false; return@Thread }
            try {
                var shown = 0L
                for (p in todo) {
                    if (!enabled(app)) break
                    paused = hold(app); if (paused != null) break
                    reading = p.name
                    val (body, boxes) = runCatching { read(app, reader, p.uri) }.getOrNull() ?: ("" to "[]")
                    d.insertWithOnConflict("text", null, ContentValues().apply {
                        put("id", p.id); put("path", p.path); put("name", p.name); put("mtime", p.taken); put("body", body); put("boxes", boxes); put("reader", READER)
                    }, SQLiteDatabase.CONFLICT_REPLACE)
                    done++
                    // An open search shows new matches within a couple of seconds.
                    val now = android.os.SystemClock.elapsedRealtime(); if (now - shown > 2000) { shown = now; version++ }
                    Thread.sleep(40) // leave room for the rest of the phone
                }
            } finally { runCatching { reader.close() }; running = false; reading = ""; version++ }
        }.apply { isDaemon = true; name = "photo-text"; start() }
    }

    fun busy() = worker?.isAlive == true

    /** One line on how far the reading is, for the search and the settings. */
    fun progress(): String? = when {
        running -> "Reading text in photos: $done of $total" + if (reading.isNotEmpty()) " · $reading" else ""
        paused != null && done < total -> "Text read in $done of $total photos. Paused because $paused. It goes on when the phone charges"
        total > 0 -> "Text read in all $total photos"
        else -> null
    }

    fun clear(c: Context) { runCatching { db(c).writableDatabase.delete("text", null, null) }; done = 0; version++ }
}

/** Finishes reading the photos overnight: while the phone charges and nobody is using it. */
class PhotoTextJob : android.app.job.JobService() {
    @Volatile private var stopped = false
    override fun onStartJob(params: android.app.job.JobParameters): Boolean {
        Thread {
            runCatching { PhotoText.scan(this, Gallery.all(this)) }
            while (!stopped && PhotoText.busy()) Thread.sleep(2000)
            if (!stopped) jobFinished(params, false)
        }.start()
        return true
    }
    override fun onStopJob(params: android.app.job.JobParameters): Boolean { stopped = true; return true }
    companion object {
        fun plan(c: Context) {
            val js = c.getSystemService(android.app.job.JobScheduler::class.java) ?: return
            if (js.getPendingJob(71) != null) return
            runCatching { js.schedule(android.app.job.JobInfo.Builder(71, android.content.ComponentName(c, PhotoTextJob::class.java)).setRequiresCharging(true).setRequiresDeviceIdle(true).build()) }
        }
    }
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
