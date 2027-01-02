package dev.wonderdesk.memories

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Pictures that stay in Albums and search but don't fill up Photos: the computer folders Ripple keeps on this phone (unless you
 * ask for them), and any album you keep out yourself. Nothing is moved or deleted.
 */
object Tucked {
    private val HOMES = listOf("Documents/Ripple Folders/", "Documents/Ripple Notes/")
    /** Where a picture sits inside the synced computer folders, such as "Ripple/Game", or null for one that isn't from a computer. */
    fun computerPath(relPath: String): String? {
        val home = HOMES.firstOrNull { relPath.startsWith(it, true) } ?: return null
        return relPath.substring(home.length).trim('/').ifEmpty { home.trimEnd('/').substringAfterLast('/') }
    }
    /** True for a picture in [folder] or in any folder below it. */
    fun inside(relPath: String, folder: String) = computerPath(relPath)?.let { it == folder || it.startsWith("$folder/") } == true
    /** The folders directly below [folder] that have pictures somewhere in them, by name, with how many. */
    fun below(relPaths: List<String>, folder: String): List<Pair<String, Int>> = relPaths.mapNotNull { computerPath(it) }.filter { it.startsWith("$folder/") }
        .groupingBy { it.substring(folder.length + 1).substringBefore('/') }.eachCount().toList().sortedBy { it.first.lowercase() }

    var showComputer by mutableStateOf(false); private set
    var albums by mutableStateOf(emptySet<String>()); private set
    @Volatile private var loaded = false
    fun load(c: Context) {
        if (loaded) return
        val p = c.getSharedPreferences("memories", Context.MODE_PRIVATE)
        showComputer = p.getBoolean("computerInPhotos", false); albums = p.getStringSet("outOfPhotos", null)?.toSet() ?: emptySet(); loaded = true
    }
    fun showComputer(c: Context, on: Boolean) { load(c); showComputer = on; c.getSharedPreferences("memories", Context.MODE_PRIVATE).edit().putBoolean("computerInPhotos", on).apply() }
    fun keepOut(c: Context, album: String, out: Boolean) { load(c); albums = if (out) albums + album else albums - album; c.getSharedPreferences("memories", Context.MODE_PRIVATE).edit().putStringSet("outOfPhotos", albums).apply() }

    fun isOut(relPath: String, album: String) = if (computerPath(relPath) != null) !showComputer else album in albums
    fun isOut(p: Photo) = isOut(p.relPath, p.album)
}

val Photo.onComputerFolder get() = Tucked.computerPath(relPath) != null
