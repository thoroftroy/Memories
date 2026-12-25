package dev.wonderdesk.cinema

import android.app.Activity
import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.wonderdesk.shared.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Photos and videos that Wayfinder lent from its Safe folder. They are read through Wayfinder, and what you make of them goes back into
 * the Safe folder: never to the gallery, and never into a list of what was opened.
 */
object SafeLink {
    private const val AUTHORITY = "dev.wonderdesk.wayfinder.safe"
    fun isSafe(u: Uri?) = u?.scheme == "content" && u.authority == AUTHORITY

    // Kept open while something is edited, with the pass Wayfinder gave for it.
    private var client: ContentProviderClient? = null; private var pass: String? = null; private var of: Uri? = null

    @Synchronized private fun ask(c: Context, u: Uri, what: String, more: Bundle = Bundle()): Bundle {
        if (of != u || client == null) { runCatching { client?.close() }; client = c.contentResolver.acquireContentProviderClient(u) ?: error("Wayfinder isn't there"); of = u; pass = client!!.call("edit", u.toString(), null)?.getString("pass") }
        return client!!.call(what, u.toString(), more.apply { putString("pass", pass) }) ?: error("Update Wayfinder to save into the Safe folder")
    }
    /** Whether the open file was lent for editing, so that it can go on after unlocking. */
    val editing get() = client != null && pass != null
    /** Keeps the Safe folder unlocked while you are busy with one of its files. Says whether it has been locked all the same. */
    fun stay(c: Context, u: Uri): Boolean = try { ask(c, u, "stay").getBoolean("locked") } catch (e: Exception) {
        drop()
        // Lent only to look at: locking takes that back.
        try { c.contentResolver.openFileDescriptor(u, "r")?.close(); false } catch (e: SecurityException) { true } catch (e: Exception) { e.message?.contains("lock", true) == true }
    }
    @Synchronized private fun drop() { runCatching { client?.close() }; client = null; of = null }

    /** Encrypts [file] into the Safe folder: as a new item called [name], or in the place of [u]. Returns when it is safely in there. */
    fun save(c: Context, u: Uri, file: File, name: String, replace: Boolean) {
        val r = try { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd -> ask(c, u, "save", Bundle().apply { putParcelable("file", fd); putString("name", name); putBoolean("replace", replace) }) } }
            catch (e: Exception) { drop(); throw IllegalStateException("The Safe folder can't be reached. Open it in Wayfinder, unlock it and try again", e) }
        if (!r.getBoolean("ok")) error(r.getString("error") ?: "Wayfinder couldn't save it")
    }
    /** A picture, by way of a file that only exists for a moment. */
    fun save(c: Context, u: Uri, name: String, replace: Boolean, write: (File) -> Unit) {
        val f = File(c.cacheDir, "safe-out-${System.nanoTime()}"); try { write(f); save(c, u, f, name, replace) } finally { f.delete() }
    }
}

/**
 * While a file from the Safe folder is open: no screenshots or recordings, a blank card in Recents, and the Safe folder stays unlocked.
 * When it is locked all the same, the screen is covered at once; what you were editing is kept underneath until it is unlocked.
 */
@Composable
fun SafeGuard(uri: Uri?) {
    if (!SafeLink.isSafe(uri)) return
    val c = LocalContext.current; val a = c as? Activity; val w = a?.window; var locked by remember(uri) { mutableStateOf(false) }
    DisposableEffect(uri) { w?.addFlags(WindowManager.LayoutParams.FLAG_SECURE); onDispose { w?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) } }
    val life = (c as? androidx.activity.ComponentActivity)?.lifecycle
    LaunchedEffect(uri) { while (true) {
        if (life == null || life.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) locked = withContext(Dispatchers.IO) { SafeLink.stay(c, uri!!) }
        delay(if (locked) 1_000 else 3_000)
    } }
    if (locked) Dialog({ a?.finish() }, DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Column(Modifier.fillMaxSize().background(Color(0xFF0E1013)).padding(32.dp), Arrangement.spacedBy(14.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Icon(WonderIcons.Lock, null, Modifier.size(44.dp), tint = Color.White)
            Text("The Safe folder is locked", color = Color.White, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
            Text(if (SafeLink.editing) "Unlock it in Wayfinder and come back here to go on where you were." else "Unlock it in Wayfinder and open this again from there.", color = Color(0xFFB4BAC4), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
            AquaButton({ c.packageManager.getLaunchIntentForPackage("dev.wonderdesk.wayfinder")?.let { runCatching { c.startActivity(it) } } }) { Text("Open Wayfinder") }
            TextButton({ a?.finish() }) { Text(if (SafeLink.editing) "Close without saving" else "Close", color = Color.White) }
        }
    }
}
