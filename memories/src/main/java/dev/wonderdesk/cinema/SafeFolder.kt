package dev.wonderdesk.cinema

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import java.io.File

/**
 * "Move to Safe folder": Wayfinder encrypts the photos and videos with the Safe folder's password and takes them out of the gallery.
 * Returns what starts it; [onMoved] runs once they are all safely inside.
 */
@Composable
fun rememberSafeMover(onMoved: (List<Uri>) -> Unit): (List<Uri>) -> Unit {
    val context = LocalContext.current
    var going by remember { mutableStateOf<List<Uri>>(emptyList()) }
    val moved by rememberUpdatedState(onMoved)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r -> if (r.resultCode == Activity.RESULT_OK) moved(going); going = emptyList() }
    return { uris ->
        if (uris.isNotEmpty()) {
            val i = Intent("dev.wonderdesk.wayfinder.SAFE_ADD").setPackage("dev.wonderdesk.wayfinder").setType("image/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            i.clipData = ClipData.newRawUri("safe", uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            going = uris
            if (runCatching { ask.launch(i) }.isFailure) Toast.makeText(context, "The Safe folder is part of Wayfinder. Install or update Wayfinder first", Toast.LENGTH_LONG).show()
        }
    }
}

/** Puts an edited video in the place of the one it was made from. */
object Overwrite {
    /** True when Memories may write to [uri] now; otherwise Android has to ask the person first. */
    fun allowed(c: Context, uri: Uri): Boolean = runCatching { c.contentResolver.openFileDescriptor(uri, "rw")!!.close() }.isSuccess

    fun request(c: Context, uri: Uri) = MediaStore.createWriteRequest(c.contentResolver, listOf(uri)).intentSender

    /**
     * Writes [edited] over [uri]. The original is copied aside first and put back if anything goes wrong half way, so there is always
     * one whole video.
     */
    fun replace(c: Context, uri: Uri, edited: File) {
        require(edited.length() > 0 && (Videos.probe(c, Uri.fromFile(edited))?.first ?: 0L) > 0) { "The edited video didn't come out right, so the original was left alone" }
        val aside = File(c.cacheDir, "original.bak")
        try {
            val size = c.contentResolver.openInputStream(uri)!!.use { i -> aside.outputStream().use { i.copyTo(it) } }
            require(size > 0) { "Couldn't read the original" }
            try { write(c, uri, edited) } catch (e: Exception) { runCatching { write(c, uri, aside) }; throw e }
        } finally { aside.delete() }
        // Its length, size and picture are different now.
        runCatching { c.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { q -> if (q.moveToFirst()) q.getString(0)?.let { android.media.MediaScannerConnection.scanFile(c.applicationContext, arrayOf(it), null, null) } } }
    }

    private fun write(c: Context, uri: Uri, from: File) {
        val n = c.contentResolver.openFileDescriptor(uri, "rwt")!!.use { fd -> java.io.FileOutputStream(fd.fileDescriptor).use { o -> from.inputStream().use { it.copyTo(o) }.also { o.flush(); o.fd.sync() } } }
        if (n != from.length()) throw java.io.IOException("The phone may be full")
    }
}
