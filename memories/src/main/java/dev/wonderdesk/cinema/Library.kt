package dev.wonderdesk.cinema

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size
import org.json.JSONObject
import java.io.File

data class Video(val id: Long, val uri: Uri, val title: String, val duration: Long, val size: Long, val width: Int, val height: Int,
                 val folder: String, val added: Long, val path: String)

object Videos {
    fun all(c: Context): List<Video> {
        val out = mutableListOf<Video>()
        val proj = arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION, MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.WIDTH, MediaStore.Video.Media.HEIGHT, MediaStore.Video.Media.BUCKET_DISPLAY_NAME, MediaStore.Video.Media.DATE_ADDED, MediaStore.Video.Media.RELATIVE_PATH)
        runCatching {
            c.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    out += Video(id, ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id), cur.getString(1) ?: "Video", cur.getLong(2), cur.getLong(3),
                        cur.getInt(4), cur.getInt(5), cur.getString(6) ?: "Videos", cur.getLong(7) * 1000, cur.getString(8) ?: "")
                }
            }
        }
        return out
    }

    private val thumbs = object : LruCache<Long, Bitmap>(40 * 1024 * 1024) { override fun sizeOf(key: Long, value: Bitmap) = value.byteCount }
    fun thumb(c: Context, v: Video): Bitmap? = thumbs.get(v.id) ?: runCatching { c.contentResolver.loadThumbnail(v.uri, Size(384, 216), null) }.getOrNull()?.also { thumbs.put(v.id, it) }

    /** Length, width and height of a video, or null if it can't be read. */
    /** Drops the kept picture of a video whose contents changed. */
    fun forget(c: Context, uri: Uri) { runCatching { thumbs.remove(android.content.ContentUris.parseId(uri)) }; dev.wonderdesk.memories.Gallery.forgetThumbs() }
    fun probe(c: Context, uri: Uri): Triple<Long, Int, Int>? = runCatching {
        val r = android.media.MediaMetadataRetriever(); r.setDataSource(c, uri)
        val d = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
        val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt() ?: 0
        val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt() ?: 0
        val rot = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        r.release(); if (rot % 180 != 0) Triple(d, h, w) else Triple(d, w, h)
    }.getOrNull()

    fun frame(c: Context, uri: Uri, atMs: Long): Bitmap? = runCatching {
        MediaMetadataRetriever().use { r -> r.setDataSource(c, uri); r.getFrameAtTime(atMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST) }
    }.getOrNull()

    /**
     * Small frames for a filmstrip, decoded straight at [width] pixels wide with one retriever. Decoding full frames and
     * shrinking them used about 8 MB per 1080p frame (more for 4K), and with the player and the export running too
     * that ran the editor out of memory.
     */
    fun strip(c: Context, uri: Uri, atMs: List<Long>, width: Int): List<Bitmap> = runCatching {
        MediaMetadataRetriever().use { r ->
            r.setDataSource(c, uri)
            atMs.mapNotNull { t -> runCatching { r.getScaledFrameAtTime(t * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, width, width) }.getOrNull() }
        }
    }.getOrDefault(emptyList())

    /** Saves into Movies/Cinema or Pictures/Cinema through MediaStore and returns the new item's uri. */
    fun publish(c: Context, src: File, name: String, image: Boolean): Uri {
        val coll = if (image) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, if (image) "image/png" else "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (image) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_MOVIES) + "/Cinema")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = c.contentResolver.insert(coll, values) ?: error("Couldn't save to your library")
        c.contentResolver.openOutputStream(uri)!!.use { o -> src.inputStream().use { it.copyTo(o) } }
        c.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }
}

/** Deletes a video from the phone. Android asks the person to confirm for files Cinema did not create. */
object VideoDeleter {
    fun delete(c: Context, uri: Uri, ask: (android.content.IntentSender) -> Unit, done: () -> Unit, fail: () -> Unit) {
        try {
            if (c.contentResolver.delete(uri, null, null) > 0) done() else fail()
        } catch (e: SecurityException) {
            val sender = runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 30) MediaStore.createDeleteRequest(c.contentResolver, listOf(uri)).intentSender
                else (e as? android.app.RecoverableSecurityException)?.userAction?.actionIntent?.intentSender
            }.getOrNull()
            if (sender != null) ask(sender) else fail()
        } catch (e: Exception) { fail() }
    }
}

/** Remembers where you stopped each video. */
object Resume {
    private fun prefs(c: Context) = c.getSharedPreferences("cinema-resume", Context.MODE_PRIVATE)
    fun get(c: Context, uri: Uri): Long = prefs(c).getString(uri.toString(), null)?.let { runCatching { JSONObject(it).getLong("pos") }.getOrNull() } ?: 0L
    fun set(c: Context, uri: Uri, pos: Long, duration: Long) {
        // Nothing from the Safe folder is remembered: this list is on the home screen, and it isn't locked.
        if (SafeLink.isSafe(uri)) return
        val e = prefs(c).edit()
        if (duration > 0 && (pos < 5_000 || pos > duration - 10_000)) e.remove(uri.toString())
        else e.putString(uri.toString(), JSONObject().put("pos", pos).put("dur", duration).put("at", System.currentTimeMillis()).toString())
        e.apply()
        // The widget only needs to catch up now and then, not every few seconds of playback.
        if (System.currentTimeMillis() - lastWidget > 60_000) { lastWidget = System.currentTimeMillis(); dev.wonderdesk.shared.refreshWidgets(c, ContinueWidget::class.java) }
    }
    private var lastWidget = 0L
    fun recent(c: Context): List<Triple<Uri, Long, Long>> = prefs(c).all.mapNotNull { (k, v) ->
        runCatching { val o = JSONObject(v as String); Triple(Uri.parse(k), o.getLong("pos"), o.getLong("at")) to o.getLong("dur") }.getOrNull()
    }.sortedByDescending { it.first.third }.map { it.first }
    fun progress(c: Context, uri: Uri): Float = prefs(c).getString(uri.toString(), null)?.let { runCatching { JSONObject(it).let { o -> o.getLong("pos").toFloat() / o.getLong("dur").coerceAtLeast(1) } }.getOrNull() } ?: 0f
}
