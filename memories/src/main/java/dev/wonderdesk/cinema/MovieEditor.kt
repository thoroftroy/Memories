@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.wonderdesk.cinema

import android.app.Activity
import android.graphics.Bitmap
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateDecay
import androidx.compose.animation.core.exponentialDecay
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import dev.wonderdesk.memories.Gallery
import dev.wonderdesk.shared.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private val Back = Color(0xFF0E1013); private val Raised = Color(0xFF1A1D22); private val Higher = Color(0xFF282C33)
private val Ink = Color(0xFFF2F4F7); private val Dim = Color(0xFF9AA1AB); private val Gold = Color(0xFFFFCF40)
private val WordsTint = Color(0xFF8A5CD6); private val SongTint = Color(0xFF2E9E6B)

private enum class Tool(val label: String) { Speed("Speed"), Volume("Volume"), Adjust("Adjust"), Filters("Filters"), Crop("Crop"), Text("Text"), Music("Music"), Fade("Fade") }

private fun clock(ms: Long): String { val t = ms.coerceAtLeast(0); return "%d:%02d.%d".format(t / 60_000, t / 1000 % 60, t / 100 % 10) }
private fun sign(v: Float) = "%+d".format((v * 100).toInt()).let { if (it == "+0" || it == "-0") "0" else it }

/**
 * The video editor. The picture stays in view the whole time; the timeline under it runs past a fixed playhead; and one row of tools at the
 * bottom opens what each needs in the same place. Everything shows at once, and everything can be undone.
 */
@Composable
fun MovieEditor(uri: Uri, title: String, onClose: () -> Unit) = WonderKitTheme {
    val context = LocalContext.current; val scope = rememberCoroutineScope()
    val desk = remember { MovieDesk(context, uri, scope) }
    var ready by remember { mutableStateOf<Boolean?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    var tool by remember { mutableStateOf<Tool?>(null) }
    var picked by remember { mutableIntStateOf(-1) }          // the chosen clip's id
    var word by remember { mutableIntStateOf(-1) }            // the chosen words' id
    var savedAt by remember { mutableIntStateOf(0) }
    var leaving by remember { mutableStateOf(false) }; var saving by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Int?>(null) }
    val safe = SafeLink.isSafe(uri)
    SafeGuard(uri)
    // White signs in the status and navigation bars over this dark screen, and back to what they were after.
    val host = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(Unit) {
        val win = (context as? Activity)?.window; val bars = win?.let { androidx.core.view.WindowInsetsControllerCompat(it, host) }
        val a = bars?.isAppearanceLightStatusBars; val b = bars?.isAppearanceLightNavigationBars; @Suppress("DEPRECATION") val nav = win?.navigationBarColor
        host.post { bars?.isAppearanceLightStatusBars = false; bars?.isAppearanceLightNavigationBars = false; @Suppress("DEPRECATION") win?.navigationBarColor = 0xFF1A1D22.toInt(); if (android.os.Build.VERSION.SDK_INT >= 29) win?.isNavigationBarContrastEnforced = false }
        onDispose { if (a != null) bars.isAppearanceLightStatusBars = a; if (b != null) bars.isAppearanceLightNavigationBars = b; @Suppress("DEPRECATION") if (nav != null) win.navigationBarColor = nav }
    }
    val movie = desk.movie
    fun say(t: String) { said = t }
    LaunchedEffect(said) { if (said != null) { delay(2600); said = null } }
    LaunchedEffect(desk.error) { desk.error?.let { say(it); desk.error = null } }
    DisposableEffect(Unit) { onDispose { desk.free(); MovieExport.cancel() } }
    LaunchedEffect(Unit) { ready = desk.add(uri, title) }
    LaunchedEffect(desk.playing) { while (desk.playing) withFrameNanos { desk.tick() } }
    val resumed = rememberIsResumed(); LaunchedEffect(resumed) { if (resumed) desk.view.onResume() else { desk.pause(); desk.view.onPause() } }
    // The clip the tools work on: the chosen one, or the one under the playhead.
    val at = movie.clips.indexOfFirst { it.id == picked }.let { if (it >= 0) it else movie.indexAt(desk.pos) }
    val clip = movie.clips.getOrNull(at)

    val pickClip = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { list -> scope.launch {
        for (u in list) { val n = context.displayName(u); busy = "Adding $n"; if (!desk.add(u, n)) say("$n can't be read") }
        busy = null
    } }
    val pickSong = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) scope.launch {
        val len = withContext(Dispatchers.IO) { runCatching { android.media.MediaMetadataRetriever().use { it.setDataSource(context, u); it.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() } }.getOrNull() ?: 0L }
        if (len <= 0) say("That sound can't be read") else { desk.change { it.copy(song = Song(u.toString(), context.displayName(u), len)) }; tool = Tool.Music }
    } }
    fun back() { when { progress != null -> {}; tool != null -> { tool = null; word = -1; desk.settle() }; picked >= 0 -> picked = -1; desk.edits != savedAt -> leaving = true; else -> onClose() } }
    BackHandler { back() }

    fun save(over: Uri?, replaceSafe: Boolean, short: Int) {
        desk.pause(); progress = 0; val app = context.applicationContext; val done = desk.edits
        val out = File(context.cacheDir, "edit.mp4"); val name = title.substringBeforeLast('.') + (if (replaceSafe) "" else " (edited)") + ".mp4"
        // Keeps the export going while you use other apps (Android would otherwise pause it).
        WonderBusy.begin(app, "Saving edited video")
        val poll = runCatching { MovieExport.start(context, desk.movie, desk.reels.toList(), short, out) { r ->
            MainScope().launch {
                if (r.isSuccess && safe) busy = "Encrypting into the Safe folder"
                val saved = r.mapCatching { f -> withContext(Dispatchers.IO) { when { safe -> SafeLink.save(context, uri, f, name, replaceSafe); over != null -> Overwrite.replace(context, over, f); else -> Videos.publish(context, f, name, image = false) }; Unit } }
                out.delete(); WonderBusy.end(app); progress = null; busy = null
                saved.onFailure { say(it.message ?: "Couldn't save the video") }.onSuccess {
                    savedAt = done; RecorderState.saved++
                    if (over != null) Videos.forget(context, over)
                    if (over != null || replaceSafe) { android.widget.Toast.makeText(app, "Saved over the original", android.widget.Toast.LENGTH_SHORT).show(); onClose() } else say(if (safe) "Saved in the Safe folder" else "Saved to Movies/Cinema")
                }
            }
        } }.getOrElse { WonderBusy.end(app); progress = null; say(it.message ?: "Couldn't save the video"); null }
        if (poll != null) MainScope().launch { while (progress != null) { val pc = poll(); if (pc >= 0 && progress != null) { progress = pc; WonderBusy.update(app, "$pc%", pc, 100) }; delay(250) } }
    }

    Box(Modifier.fillMaxSize().background(Back)) {
        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
            Row(Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Plain(WonderIcons.Close, "Close", onClick = { back() })
                Plain(WonderIcons.Undo, "Undo", desk.canUndo) { desk.undo() }; Plain(WonderIcons.Redo, "Redo", desk.canRedo) { desk.redo() }
                Text(title, Modifier.weight(1f).padding(horizontal = 6.dp), color = Dim, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Plain(WonderIcons.PhotoCamera, "Save this picture", movie.clips.isNotEmpty()) {
                    desk.pause(); val f = desk.reels[movie.clips[0].src]; val (w, h) = movie.size(f.w, f.h, 0)
                    desk.view.grab(w, h) { b -> scope.launch {
                        val n = title.substringBeforeLast('.') + " " + clock(desk.pos).replace(':', '.') + ".jpg"
                        val r = withContext(Dispatchers.IO) { runCatching { requireNotNull(b) { "There is no picture yet" }; if (safe) SafeLink.save(context, uri, n, false) { o -> o.outputStream().use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } } else Gallery.saveImage(context, b, n, false); Unit } }
                        say(r.fold({ if (safe) "Picture saved in the Safe folder" else "Picture saved" }, { it.message ?: "Couldn't save the picture" }))
                    } }
                }
                Spacer(Modifier.width(4.dp))
                Box(Modifier.clip(RoundedCornerShape(20.dp)).background(if (movie.clips.isEmpty()) Higher else wonderPalette().accent).clickable(enabled = movie.clips.isNotEmpty() && progress == null) { desk.pause(); saving = true }.padding(horizontal = 18.dp, vertical = 8.dp)) { Text("Save", color = Color.White, fontWeight = FontWeight.SemiBold) }
                Spacer(Modifier.width(6.dp))
            }
            when (ready) {
                null -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Ink) }
                false -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) { Text("This video can't be read, so it can't be edited.", color = Ink) }
                else -> {
                    Stage(desk, tool, word, onWord = { word = it; if (it >= 0) tool = Tool.Text }, Modifier.weight(1f).fillMaxWidth().pointerInput(Unit) { detectTapGestures { picked = -1 } })
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(clock(desk.pos), Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.labelLarge)
                        Plain(WonderIcons.SkipPrevious, "One picture back") { desk.nudge(-1) }
                        Box(Modifier.size(50.dp).clip(CircleShape).background(Higher).clickable(onClickLabel = if (desk.playing) "Pause" else "Play") { desk.toggle() }, contentAlignment = Alignment.Center) { Icon(if (desk.playing) WonderIcons.Pause else WonderIcons.PlayArrow, if (desk.playing) "Pause" else "Play", Modifier.size(30.dp), tint = Ink) }
                        Plain(WonderIcons.SkipNext, "One picture forward") { desk.nudge(1) }
                        Text(clock(movie.total), Modifier.weight(1f), color = Dim, style = MaterialTheme.typography.labelLarge, textAlign = androidx.compose.ui.text.style.TextAlign.End)
                    }
                    Timeline(desk, picked, word, onPick = { picked = it; if (it >= 0) { word = -1; if (tool == Tool.Text) tool = null } }, onWord = { word = it; picked = -1; tool = Tool.Text }, onSong = { picked = -1; tool = Tool.Music }, onAdd = { pickClip.launch(arrayOf("video/*")) })
                    AnimatedContent(tool, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "tool") { t ->
                        if (t == null) ToolBar(movie, clip, picked >= 0,
                            onTool = { k -> desk.pause(); tool = k; if (k == Tool.Text) word = movie.wordsAt(desk.pos).firstOrNull()?.id ?: -1 },
                            onSplit = { val m = desk.movie.split(desk.pos); if (m == null) say("Move the playhead further into a clip to split it") else { desk.change { m }; picked = -1 } },
                            onDelete = { if (movie.clips.size > 1) { desk.change { it.remove(at) }; picked = -1 } else say("This is the only clip. Drag its ends to make it shorter") },
                            onTwice = { desk.change { it.twice(at) } }, onTurn = { desk.change { m -> m.with(at) { it.copy(turn = (it.turn + 90) % 360) } } }, onFlip = { desk.change { m -> m.with(at) { it.copy(flip = !it.flip) } } },
                            onMove = { by -> clip?.let { c -> desk.change { it.move(at, at + by) }; picked = c.id; desk.show(desk.movie.startOf(desk.movie.clips.indexOfFirst { it.id == c.id })) } }, canLeft = at > 0, canRight = at < movie.clips.lastIndex,
                            onAdd = { pickClip.launch(arrayOf("video/*")) }, onLetGo = { picked = -1 })
                        else ToolPanel(t, desk, at, word, onWord = { word = it }, onSong = { pickSong.launch(arrayOf("audio/*")) }, say = ::say) { tool = null; word = -1; desk.settle() }
                    }
                }
            }
        }
        said?.let { Text(it, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 24.dp, end = 24.dp).clip(RoundedCornerShape(20.dp)).background(Color(0xF0282C33)).padding(horizontal = 18.dp, vertical = 10.dp), color = Ink, style = MaterialTheme.typography.bodyMedium) }
        if (progress != null || busy != null) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .72f)).pointerInput(Unit) { awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } } }, contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                val pc = progress
                if (pc != null && busy == null) { Box(contentAlignment = Alignment.Center) { CircularProgressIndicator(progress = { pc / 100f }, Modifier.size(96.dp), color = Ink, trackColor = Higher, strokeWidth = 6.dp); Text("$pc%", color = Ink, style = MaterialTheme.typography.titleMedium) } } else CircularProgressIndicator(color = Ink)
                Text(busy ?: "Saving your video", color = Ink); if (pc != null && busy == null) { Text("You can use other apps meanwhile", color = Dim, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { MovieExport.cancel(); WonderBusy.end(context.applicationContext); progress = null }) { Text("Cancel", color = Gold) } }
            }
        }
    }
    if (leaving) ConfirmDialog("Throw away your changes?", "The video itself stays as it was.", "Throw away", onConfirm = { leaving = false; onClose() }, onDismiss = { leaving = false }, danger = true)
    if (saving) SaveDialog(uri, title, desk, safe, onDismiss = { saving = false }) { over, replaceSafe, short -> saving = false; save(over, replaceSafe, short) }
}

/** The picture, as large as it fits. Tap plays, holding shows it unedited; with Crop or Text open, fingers move and pinch those. */
@Composable
private fun Stage(desk: MovieDesk, tool: Tool?, word: Int, onWord: (Int) -> Unit, modifier: Modifier) {
    val movie = desk.movie; val first = movie.clips.firstOrNull()?.let { desk.reels.getOrNull(it.src) } ?: return
    val (w, h) = movie.size(first.w, first.h, 0)
    val nowTool by rememberUpdatedState(tool); val nowWord by rememberUpdatedState(word); val pick by rememberUpdatedState(onWord)
    BoxWithConstraints(modifier.padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
        val k = min(constraints.maxWidth / w.toFloat(), constraints.maxHeight / h.toFloat()); val d = LocalDensity.current
        Box(with(d) { Modifier.size((w * k).toDp(), (h * k).toDp()) }) {
            AndroidView({ desk.view }, Modifier.fillMaxSize())
            Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Video preview" }.pointerInput(desk) {
                awaitEachGesture {
                    val down = awaitFirstDown(); val t = nowTool; val m0 = desk.movie; val W = size.width; val H = size.height
                    val hit = if (t == Tool.Crop) null else m0.wordsAt(desk.pos).lastOrNull { WordsPaint.box(it, W, H).contains(down.position.x, down.position.y) }
                    if (hit != null && t == Tool.Text) pick(hit.id)
                    val id = if (t == Tool.Text) hit?.id ?: nowWord else -1
                    var moved = 0f; var many = false; var held = false; val began = System.currentTimeMillis()
                    while (true) {
                        val e = if (!held && moved < viewConfiguration.touchSlop && !many) withTimeoutOrNull(max(1L, 450 - (System.currentTimeMillis() - began))) { awaitPointerEvent() } else awaitPointerEvent()
                        if (e == null) { held = true; if (t != Tool.Crop && id < 0) desk.compare(true); continue }
                        if (e.changes.none { it.pressed }) { e.changes.forEach { it.consume() }; break }
                        if (e.changes.count { it.pressed } > 1) many = true
                        val pan = e.calculatePan(); val zoom = e.calculateZoom(); moved += pan.getDistance()
                        if (moved >= viewConfiguration.touchSlop || many) {
                            if (t == Tool.Crop) desk.change("frame") { m -> val c = m.clips[m.indexAt(desk.pos)]; val r = desk.reels[c.src]; val f = m.framing; val z = (f.zoom * zoom).coerceIn(1f, 8f)
                                m.copy(framing = Geometry.hold(f.copy(zoom = z, panX = f.panX * z / f.zoom + pan.x / W, panY = f.panY * z / f.zoom + pan.y / H), w.toFloat(), h.toFloat(), r.w.toFloat(), r.h.toFloat(), c.turn)) }
                            else if (id >= 0) desk.change("words") { m -> m.copy(words = m.words.map { if (it.id != id) it else {
                                var x = it.x + pan.x / W; var y = it.y + pan.y / H
                                it.copy(x = x.coerceIn(.02f, .98f), y = y.coerceIn(.02f, .98f), size = (it.size * zoom).coerceIn(.02f, .3f)) } }) }
                        }
                        e.changes.forEach { if (it.positionChanged()) it.consume() }
                    }
                    if (desk.original) desk.compare(false)
                    desk.settle()
                    if (!held && moved < viewConfiguration.touchSlop && !many) { if (hit != null) { desk.pause(); pick(hit.id) } else if (t != Tool.Text) desk.toggle() }
                }
            }) {
                if (tool == Tool.Crop) { for (i in 1..2) { drawLine(Color.White.copy(alpha = .4f), Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 1.5f); drawLine(Color.White.copy(alpha = .4f), Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 1.5f) }; drawRect(Color.White, style = Stroke(3f)) }
                if (tool == Tool.Text) movie.words.firstOrNull { it.id == word && desk.pos in it.start until it.end && it.text.isNotBlank() }?.let { val b = WordsPaint.box(it, size.width.toInt(), size.height.toInt())
                    drawRoundRect(Gold, Offset(b.left, b.top), Size(b.width(), b.height()), CornerRadius(8f), style = Stroke(3f)) }
            }
            if (desk.original) Text("Original", Modifier.align(Alignment.TopCenter).padding(8.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = .6f)).padding(horizontal = 12.dp, vertical = 4.dp), color = Ink, style = MaterialTheme.typography.labelMedium)
        }
    }
}

/**
 * The timeline runs under a playhead that stays in the middle. Drag to move through the movie, pinch for more or less detail, tap a clip
 * to choose it and pull its gold ends to trim. Words and music have a row of their own.
 */
@Composable
private fun Timeline(desk: MovieDesk, picked: Int, word: Int, onPick: (Int) -> Unit, onWord: (Int) -> Unit, onSong: () -> Unit, onAdd: () -> Unit) {
    val d = LocalDensity.current; val scope = rememberCoroutineScope(); val movie = desk.movie
    var perMs by remember { mutableFloatStateOf(0f) }
    /** While the front of a clip is pulled, how far the view runs ahead of the playhead, so the clip's other end stays put. */
    var shift by remember { mutableLongStateOf(0L) }
    var fling by remember { mutableStateOf<Job?>(null) }
    val rowTop = with(d) { 20.dp.toPx() }; val rowH = with(d) { 56.dp.toPx() }; val wordsTop = rowTop + rowH + with(d) { 6.dp.toPx() }; val laneH = with(d) { 22.dp.toPx() }; val gap = with(d) { 4.dp.toPx() }
    val songTop = wordsTop + (if (movie.words.isEmpty()) 0f else laneH + gap); val grip = with(d) { 16.dp.toPx() }
    val height = 82.dp + (if (movie.words.isEmpty()) 0.dp else 26.dp) + (if (movie.song == null) 0.dp else 26.dp) + 6.dp
    val nowPicked by rememberUpdatedState(picked); val nowWord by rememberUpdatedState(word); val pick by rememberUpdatedState(onPick); val pickWord by rememberUpdatedState(onWord); val song by rememberUpdatedState(onSong); val add by rememberUpdatedState(onAdd)
    val nowSongTop by rememberUpdatedState(songTop)
    val label = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA1AB.toInt(); textSize = with(d) { 10.dp.toPx() }; textAlign = android.graphics.Paint.Align.CENTER } }
    val inBar = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE; textSize = with(d) { 11.dp.toPx() } } }
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).background(Color(0xFF14171B))) {
        val width = constraints.maxWidth.toFloat()
        if (perMs == 0f && movie.total > 0) perMs = (width * 1.8f / movie.total).coerceIn(width / 600_000f, width / 1_500f)
        val low = min(width * .5f / movie.total.coerceAtLeast(1), width / 2_000f)
        val nowLow by rememberUpdatedState(low)
        Canvas(Modifier.fillMaxSize().semantics { contentDescription = "Timeline" }.pointerInput(desk) {
            awaitEachGesture {
                val down = awaitFirstDown(); val flew = fling?.isActive == true; fling?.cancel(); val mid = size.width / 2f
                fun x(t: Long) = mid + (t - desk.pos - shift) * perMs
                fun time(px: Float) = desk.pos + ((px - mid) / perMs).toLong()
                val m0 = desk.movie; val p0 = desk.pos; val y = down.position.y; val dx0 = down.position.x
                val ci = m0.clips.indexOfFirst { it.id == nowPicked }; val w0 = m0.words.firstOrNull { it.id == nowWord }
                val inClips = y in rowTop - gap..rowTop + rowH + gap; val inWords = m0.words.isNotEmpty() && y in wordsTop - gap..wordsTop + laneH + gap
                // 0 not yet known, 1 through time, 2 a clip's front, 3 its end, 4 pinch, 5 words' front, 6 their end, 7 all of them
                var mode = 0
                if (inClips && ci >= 0) { val a = x(m0.startOf(ci)); val b = a + m0.clips[ci].len * perMs; if (dx0 in a - grip * 1.7f..a + grip * .5f) mode = 2 else if (dx0 in b - grip * .5f..b + grip * 1.7f) mode = 3 }
                if (inWords && w0 != null) { val a = x(w0.start); val b = x(w0.end); if (dx0 in a - grip * 1.5f..a + grip * .4f) mode = 5 else if (dx0 in b - grip * .4f..b + grip * 1.5f) mode = 6 }
                val grabbed = mode != 0; var moved = false; val speed = VelocityTracker(); speed.addPosition(down.uptimeMillis, down.position)
                if (mode == 2 || mode == 3) desk.pause()
                while (true) {
                    val e = awaitPointerEvent(); val on = e.changes.filter { it.pressed }; if (on.isEmpty()) { e.changes.forEach { it.consume() }; break }
                    if (on.size > 1 && !grabbed) { mode = 4; moved = true }
                    val c = on.firstOrNull { it.id == down.id } ?: on[0]; val dx = c.position.x - dx0
                    if (!moved && abs(dx) > viewConfiguration.touchSlop) { moved = true; if (mode == 0) { mode = if (inWords && w0 != null && dx0 in x(w0.start)..x(w0.end)) 7 else 1; if (mode == 1) desk.pause() } }
                    if (moved) when (mode) {
                        4 -> if (e.calculateCentroidSize() > 0f) perMs = (perMs * e.calculateZoom()).coerceIn(nowLow, size.width / 700f)
                        1 -> { speed.addPosition(c.uptimeMillis, c.position); desk.show(p0 - (dx / perMs).toLong(), exact = false) }
                        2, 3 -> { val k = m0.clips[ci]; val by = (dx / perMs * k.speed).toLong(); val dur = desk.reels[k.src].dur
                            val m = if (mode == 2) m0.trim(ci, k.start + by, k.end, dur) else m0.trim(ci, k.start, k.end + by, dur); val n = m.clips[ci]
                            desk.peekAt(n, if (mode == 2) n.start else max(n.start, n.end - 40)); desk.change("trim") { m }; if (mode == 2) shift = n.len - k.len }
                        5, 6, 7 -> { val by = (dx / perMs).toLong(); val z = w0!!
                            desk.change("span") { m -> m.copy(words = m.words.map { if (it.id != z.id) it else when (mode) { 5 -> it.copy(start = (z.start + by).coerceIn(0, z.end - 300)); 6 -> it.copy(end = (z.end + by).coerceIn(z.start + 300, max(z.start + 300, m.total))); else -> { val s = (z.start + by).coerceIn(0, max(0, m.total - (z.end - z.start))); it.copy(start = s, end = s + z.end - z.start) } } }) } }
                    }
                    e.changes.forEach { it.consume() }
                }
                desk.settle()
                when {
                    mode == 2 || mode == 3 -> { val i = desk.movie.clips.indexOfFirst { it.id == nowPicked }; val s = shift; shift = 0
                        if (moved && i >= 0) { val a = desk.movie.startOf(i); desk.show(if (mode == 2) (if (p0 >= m0.startOf(i)) (p0 + s).coerceAtLeast(a) else p0) else min(p0, desk.movie.total)) } else desk.show(p0) }
                    mode == 1 -> { val v = -speed.calculateVelocity().x
                        fling = scope.launch { if (abs(v) > 400f) { val start = desk.pos; AnimationState(0f, v).animateDecay(exponentialDecay(1.6f)) { val t = start + (value / perMs).toLong(); desk.show(t, exact = false); if (t < 0 || t > desk.movie.total) cancelAnimation() } }; desk.show(desk.pos) } }
                    !moved && !flew && !grabbed -> { val t = time(dx0); val m = desk.movie
                        when {
                            inWords -> m.words.lastOrNull { t in it.start until it.end }?.let { pickWord(it.id); if (desk.pos !in it.start until it.end) desk.show(it.start) } ?: pick(-1)
                            m.song != null && y in nowSongTop - gap..nowSongTop + laneH + gap && t in 0..m.total -> song()
                            inClips && t in 0 until m.total -> { val c = m.clips[m.indexAt(t)]; pick(if (c.id == nowPicked) -1 else c.id) }
                            inClips && t >= m.total && dx0 < x(m.total) + rowH * 1.5f -> add()
                            else -> pick(-1)
                        } }
                }
            }
        }) {
            if (perMs <= 0f) return@Canvas
            val mid = size.width / 2; fun x(t: Long) = mid + (t - desk.pos - shift) * perMs
            // Seconds along the top.
            val every = listOf(200L, 500L, 1_000L, 2_000L, 5_000L, 10_000L, 30_000L, 60_000L, 300_000L).firstOrNull { it * perMs > 58.dp.toPx() } ?: 600_000L
            var s = max(0L, (desk.pos + shift - (mid / perMs).toLong()) / every * every)
            while (s <= movie.total && x(s) < size.width + 60) { drawIntoCanvas { it.nativeCanvas.drawText(if (every < 1000) "%d.%d".format(s / 1000, s / 100 % 10) else "%d:%02d".format(s / 60_000, s / 1000 % 60), x(s), 12.dp.toPx(), label) }; drawCircle(Dim.copy(alpha = .5f), 2f, Offset(x(s + every / 2), 8.dp.toPx())); s += every }
            var a = 0L
            for (c in movie.clips) {
                val l = x(a) + 1.5f; val r = x(a + c.len) - 1.5f; a += c.len
                if (r < -grip || l > size.width + grip || r <= l) continue
                val shape = Path().apply { addRoundRect(androidx.compose.ui.geometry.RoundRect(l, rowTop, r, rowTop + rowH, CornerRadius(6.dp.toPx()))) }
                val reel = desk.reels.getOrNull(c.src) ?: continue
                clipPath(shape) {
                    drawRect(Higher, Offset(l, rowTop), Size(r - l, rowH)); val tile = rowH * (reel.w.toFloat() / reel.h).coerceIn(.6f, 1.6f)
                    // Tiles belong to moments of the video, so they don't swim while its front is trimmed.
                    val origin = l - c.start / c.speed * perMs; var k = ((max(l, 0f) - origin) / tile).toInt()
                    while (origin + k * tile < min(r, size.width)) { val x0 = origin + k * tile; reel.near(((k + .5f) * tile / perMs * c.speed).toLong().coerceIn(0, reel.dur))?.let { b ->
                        val ba = b.width.toFloat() / b.height; val ta = tile / rowH; val sw = if (ba > ta) (b.height * ta).toInt() else b.width; val sh = if (ba > ta) b.height else (b.width / ta).toInt()
                        drawImage(b.asImageBitmap(), IntOffset((b.width - sw) / 2, (b.height - sh) / 2), IntSize(sw.coerceAtLeast(1), sh.coerceAtLeast(1)), IntOffset(x0.toInt(), rowTop.toInt()), IntSize(tile.toInt() + 1, rowH.toInt())) }; k++ }
                    val tag = listOfNotNull(if (c.speed != 1f) "%s×".format(c.speed.toString().removeSuffix(".0")) else null, if (c.volume == 0f) "muted" else null).joinToString("  ")
                    if (tag.isNotEmpty()) { val tw = inBar.measureText(tag); drawRoundRect(Color.Black.copy(alpha = .6f), Offset(l + 5.dp.toPx(), rowTop + 5.dp.toPx()), Size(tw + 10.dp.toPx(), 17.dp.toPx()), CornerRadius(9.dp.toPx())); drawIntoCanvas { it.nativeCanvas.drawText(tag, l + 10.dp.toPx(), rowTop + 17.5f.dp.toPx(), inBar) } }
                }
                if (c.id == picked) {
                    drawRect(Gold, Offset(l, rowTop - 1), Size(r - l, rowH + 2), style = Stroke(3.dp.toPx()))
                    for ((gx, sideX) in listOf(l - grip to -1, r to 1)) { drawRoundRect(Gold, Offset(gx, rowTop - 2.dp.toPx()), Size(grip, rowH + 4.dp.toPx()), CornerRadius(5.dp.toPx())); drawLine(Color(0xFF5B4708), Offset(gx + grip / 2 - sideX, rowTop + rowH * .34f), Offset(gx + grip / 2 - sideX, rowTop + rowH * .66f), 2.5f.dp.toPx(), androidx.compose.ui.graphics.StrokeCap.Round) }
                }
            }
            // A place to add the next video.
            val e = x(movie.total) + grip + 6.dp.toPx(); if (e < size.width) { drawRoundRect(Higher, Offset(e, rowTop + rowH * .14f), Size(rowH * .72f, rowH * .72f), CornerRadius(9.dp.toPx())); val cx = e + rowH * .36f; val cy = rowTop + rowH * .5f; drawLine(Ink, Offset(cx - 8.dp.toPx(), cy), Offset(cx + 8.dp.toPx(), cy), 5f); drawLine(Ink, Offset(cx, cy - 8.dp.toPx()), Offset(cx, cy + 8.dp.toPx()), 5f) }
            fun bar(from: Long, to: Long, top: Float, tint: Color, text: String, chosen: Boolean) { val l = x(from); val r = max(x(to), l + 6f); if (r < 0 || l > size.width) return
                drawRoundRect(tint.copy(alpha = if (chosen) 1f else .75f), Offset(l, top), Size(r - l, laneH), CornerRadius(5.dp.toPx())); clipRect(l, top, r, top + laneH) { drawIntoCanvas { it.nativeCanvas.drawText(text, max(l, 0f) + 8.dp.toPx(), top + 15.dp.toPx(), inBar) } }
                if (chosen) { drawRoundRect(Gold, Offset(l, top), Size(r - l, laneH), CornerRadius(5.dp.toPx()), style = Stroke(2.dp.toPx())); for (gx in listOf(l - grip * .6f, r - grip * .1f)) drawRoundRect(Gold, Offset(gx, top - 1), Size(grip * .7f, laneH + 2), CornerRadius(4.dp.toPx())) } }
            for (t in movie.words.sortedBy { it.id == word }) bar(t.start, t.end, wordsTop, WordsTint, t.text.ifBlank { "Text" }.replace('\n', ' '), t.id == word)
            movie.song?.let { bar(0, movie.total, songTop, SongTint, "♪  " + it.name, false) }
            // The playhead.
            drawLine(Color.Black.copy(alpha = .5f), Offset(mid, 0f), Offset(mid, size.height), 4.dp.toPx()); drawLine(Color.White, Offset(mid, 0f), Offset(mid, size.height), 2.dp.toPx())
        }
    }
}

@Composable
private fun ToolBar(movie: Movie, clip: Clip?, chosen: Boolean, onTool: (Tool) -> Unit, onSplit: () -> Unit, onDelete: () -> Unit, onTwice: () -> Unit, onTurn: () -> Unit, onFlip: () -> Unit, onMove: (Int) -> Unit, canLeft: Boolean, canRight: Boolean, onAdd: () -> Unit, onLetGo: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(78.dp).background(Raised), verticalAlignment = Alignment.CenterVertically) {
        // The one used most stays where it is; the others scroll, from the start again when a clip is chosen or let go.
        Spacer(Modifier.width(6.dp)); if (chosen) ToolButton(WonderIcons.Apps, "All tools", onClick = onLetGo); ToolButton(WonderIcons.ContentCut, "Split", onClick = onSplit)
        Box(Modifier.width(1.dp).height(36.dp).background(Higher))
        key(chosen) { Row(Modifier.weight(1f).scrollRow().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        // With a clip chosen its own tools come first.
        if (chosen) { ToolButton(WonderIcons.Delete, "Delete", onClick = onDelete) }
        else ToolButton(WonderIcons.Add, "Add clip", onClick = onAdd)
        ToolButton(WonderIcons.Speed, "Speed", on = clip != null && clip.speed != 1f) { onTool(Tool.Speed) }
        ToolButton(if (movie.mute || clip?.volume == 0f) WonderIcons.VolumeOff else WonderIcons.VolumeUp, "Volume", on = movie.mute || clip != null && clip.volume != 1f) { onTool(Tool.Volume) }
        if (chosen) { ToolButton(WonderIcons.ArrowBack, "Earlier", canLeft) { onMove(-1) }; ToolButton(WonderIcons.ArrowForward, "Later", canRight) { onMove(1) }; ToolButton(WonderIcons.ContentCopy, "Duplicate", onClick = onTwice) }
        if (!chosen) {
            ToolButton(WonderIcons.Tune, "Adjust", on = movie.look.copy(filter = 0, strength = 1f) != Look()) { onTool(Tool.Adjust) }
            ToolButton(WonderIcons.Palette, "Filters", on = movie.look.filter != 0) { onTool(Tool.Filters) }
            ToolButton(WonderIcons.Crop, "Crop", on = movie.framing != Framing()) { onTool(Tool.Crop) }
            ToolButton(WonderIcons.FormatSize, "Text", on = movie.words.isNotEmpty()) { onTool(Tool.Text) }
            ToolButton(WonderIcons.MusicNote, "Music", on = movie.song != null) { onTool(Tool.Music) }
        }
        ToolButton(WonderIcons.RotateRight, "Rotate", on = clip != null && clip.turn != 0, onClick = onTurn); ToolButton(WonderIcons.SwapHoriz, "Flip", on = clip?.flip == true, onClick = onFlip)
        if (!chosen) ToolButton(WonderIcons.DarkMode, "Fade", on = movie.fadeIn || movie.fadeOut) { onTool(Tool.Fade) }
        } }
    }
}

@Composable
private fun ToolButton(icon: ImageVector, label: String, enabled: Boolean = true, on: Boolean = false, onClick: () -> Unit) {
    val tint = if (!enabled) Dim.copy(alpha = .4f) else Ink
    Column(Modifier.width(68.dp).clip(RoundedCornerShape(12.dp)).clickable(enabled = enabled, onClick = onClick).padding(vertical = 9.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Box { Icon(icon, null, Modifier.size(25.dp), tint = tint); if (on) Box(Modifier.align(Alignment.TopEnd).offset(5.dp, (-2).dp).size(7.dp).clip(CircleShape).background(Gold)) }
        Text(label, color = tint, style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
}

@Composable
private fun Plain(icon: ImageVector, what: String, enabled: Boolean = true, onClick: () -> Unit) = IconButton(onClick, enabled = enabled) { Icon(icon, what, tint = if (enabled) Ink else Dim.copy(alpha = .4f)) }

@Composable
private fun Pill(label: String, on: Boolean, onClick: () -> Unit) = Text(label, Modifier.clip(RoundedCornerShape(18.dp)).background(if (on) Ink else Higher).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp), color = if (on) Color(0xFF14171B) else Ink, style = MaterialTheme.typography.labelLarge, maxLines = 1)

/** A slider with its name and value; a tap on the value puts it back. */
@Composable
private fun Dial(label: String, value: Float, range: ClosedFloatingPointRange<Float>, rest: Float, show: (Float) -> String, onDone: () -> Unit, onChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) { Text(label, Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.labelLarge)
            Text(show(value), Modifier.clip(RoundedCornerShape(8.dp)).clickable(onClickLabel = "Back to normal") { onChange(rest); onDone() }.padding(horizontal = 8.dp, vertical = 2.dp), color = if (value == rest) Dim else Gold, style = MaterialTheme.typography.labelLarge) }
        // The middle holds a little, so it is easy to come back to.
        Slider(value, { v -> onChange(if (abs(v - rest) < (range.endInclusive - range.start) * .018f) rest else v) }, Modifier.height(36.dp), valueRange = range, onValueChangeFinished = onDone, colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = wonderPalette().accent, inactiveTrackColor = Higher))
    }
}

private class Knob(val label: String, val low: Float, val get: (Look) -> Float, val set: (Look, Float) -> Look)
private val KNOBS = listOf(
    Knob("Brightness", -1f, { it.brightness }, { l, v -> l.copy(brightness = v) }), Knob("Contrast", -1f, { it.contrast }, { l, v -> l.copy(contrast = v) }), Knob("Exposure", -1f, { it.exposure }, { l, v -> l.copy(exposure = v) }),
    Knob("Highlights", -1f, { it.highlights }, { l, v -> l.copy(highlights = v) }), Knob("Shadows", -1f, { it.shadows }, { l, v -> l.copy(shadows = v) }), Knob("Colour", -1f, { it.saturation }, { l, v -> l.copy(saturation = v) }),
    Knob("Warmth", -1f, { it.warmth }, { l, v -> l.copy(warmth = v) }), Knob("Tint", -1f, { it.tint }, { l, v -> l.copy(tint = v) }), Knob("Sharpness", 0f, { it.sharpness }, { l, v -> l.copy(sharpness = v) }),
    Knob("Vignette", 0f, { it.vignette }, { l, v -> l.copy(vignette = v) }), Knob("Fade", 0f, { it.fade }, { l, v -> l.copy(fade = v) }))

@Composable
private fun ToolPanel(t: Tool, desk: MovieDesk, at: Int, word: Int, onWord: (Int) -> Unit, onSong: () -> Unit, say: (String) -> Unit, onDone: () -> Unit) {
    val movie = desk.movie; val clip = movie.clips.getOrNull(at) ?: return; val scope = rememberCoroutineScope()
    fun look(step: String? = "look", f: (Look) -> Look) = desk.change(step) { it.copy(look = f(it.look)) }
    val many = movie.clips.size > 1
    Column(Modifier.fillMaxWidth().background(Raised).padding(start = 16.dp, end = 16.dp, bottom = 10.dp)) {
        Row(Modifier.fillMaxWidth().height(46.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(t.label + if (many && (t == Tool.Speed || t == Tool.Volume)) " of clip ${at + 1}" else "", Modifier.weight(1f), color = Ink, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            val reset: (() -> Unit)? = when (t) {
                Tool.Adjust -> if (movie.look.copy(filter = 0, strength = 1f) != Look()) ({ look(null) { Look(filter = it.filter, strength = it.strength) } }) else null
                Tool.Crop -> if (movie.framing != Framing()) ({ desk.change { it.copy(framing = Framing()) } }) else null
                else -> null
            }
            if (reset != null) TextButton(onClick = reset) { Text("Reset", color = Dim) }
            TextButton(onClick = onDone) { Text("Done", color = Gold, fontWeight = FontWeight.SemiBold) }
        }
        when (t) {
            Tool.Speed -> {
                fun set(v: Float, step: String?) = desk.change(step) { m -> m.with(at) { it.copy(speed = v) } }
                Row(Modifier.scrollRow().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for (v in listOf(.25f, .5f, .75f, 1f, 1.5f, 2f, 3f, 4f)) Pill(if (v == 1f) "Normal" else v.toString().removeSuffix(".0") + "×", clip.speed == v) { set(v, null) } }
                // Even steps for slower and faster: halfway to the left is as much slower as halfway to the right is faster.
                Dial("Plays for ${clock(clip.len)}", kotlin.math.log2(clip.speed), -2f..2f, 0f, { "%.2f×".format(clip.speed) }, desk::settle) { v -> set((Math.pow(2.0, v.toDouble()) * 20).toInt().coerceAtLeast(5) / 20f, "speed") }
                if (many) TextButton(onClick = { desk.change { m -> m.copy(clips = m.clips.map { it.copy(speed = clip.speed) }) } }) { Text("Use for all clips", color = Dim) }
            }
            Tool.Volume -> {
                if (!movie.mute) Dial("Sound of the video", clip.volume, 0f..2f, 1f, { "${(it * 100).toInt()}%" }, desk::settle) { v -> desk.change("volume") { m -> m.with(at) { it.copy(volume = v) } } }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill(if (many) "Mute every clip" else "Mute", movie.mute) { desk.change { it.copy(mute = !it.mute) } }
                    if (many && !movie.mute) Pill("Use for all clips", false) { desk.change { m -> m.copy(clips = m.clips.map { it.copy(volume = clip.volume) }) } } }
            }
            Tool.Adjust -> {
                var i by remember { mutableIntStateOf(0) }; var measuring by remember { mutableStateOf(false) }; val k = KNOBS[i]
                Dial(k.label, k.get(movie.look), k.low..1f, 0f, ::sign, desk::settle) { v -> look("look$i") { k.set(it, v) } }
                Row(Modifier.scrollRow(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pill(if (measuring) "Measuring…" else "Auto", false) { if (!measuring) { measuring = true; scope.launch { val r = desk.reels[clip.src]; val l = withContext(Dispatchers.Default) { autoLook(r.strip.values.toList()) }; measuring = false
                        if (l == null) say("Couldn't measure this video") else look(null) { l.copy(filter = it.filter, strength = it.strength) } } } }
                    KNOBS.forEachIndexed { n, q -> val v = q.get(movie.look); Pill(if (v == 0f) q.label else q.label + " " + sign(v), n == i) { i = n; desk.settle() } }
                }
            }
            Tool.Filters -> {
                val b = desk.reels.getOrNull(clip.src)?.near(movie.sourceTime(at, desk.pos.coerceIn(movie.startOf(at), movie.startOf(at) + clip.len)))
                Row(Modifier.scrollRow(), horizontalArrangement = Arrangement.spacedBy(10.dp)) { Filter.all.forEachIndexed { n, f -> val on = movie.look.filter == n
                    Column(Modifier.clickable { look(null) { it.copy(filter = n, strength = if (it.filter == 0) 1f else it.strength) } }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(62.dp).clip(RoundedCornerShape(10.dp)).background(Higher).border(if (on) 2.5f.dp else 0.dp, if (on) Gold else Color.Transparent, RoundedCornerShape(10.dp))) {
                            if (b != null) Image(b.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = ColorFilter.colorMatrix(ColorMatrix(f.m.let { m -> floatArrayOf(m[0], m[1], m[2], 0f, m[3] * 255, m[4], m[5], m[6], 0f, m[7] * 255, m[8], m[9], m[10], 0f, m[11] * 255, 0f, 0f, 0f, 1f, 0f) }))) }
                        Text(f.name, Modifier.padding(top = 4.dp), color = if (on) Gold else Dim, style = MaterialTheme.typography.labelSmall) } } }
                if (movie.look.filter != 0) Dial("Strength", movie.look.strength, 0f..1f, 1f, { "${(it * 100).toInt()}%" }, desk::settle) { v -> look("strength") { it.copy(strength = v) } }
            }
            Tool.Crop -> {
                val f = movie.framing; val r = desk.reels[clip.src]
                fun set(step: String?, n: Framing) = desk.change(step) { m -> val first = desk.reels[m.clips[0].src]; val (w, h) = m.copy(framing = n).size(first.w, first.h, 0); m.copy(framing = Geometry.hold(n, w.toFloat(), h.toFloat(), r.w.toFloat(), r.h.toFloat(), clip.turn)) }
                Row(Modifier.scrollRow().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { for ((n, a) in listOf("Original" to null, "9:16" to 9f / 16, "1:1" to 1f, "4:5" to .8f, "3:4" to .75f, "4:3" to 4f / 3, "16:9" to 16f / 9, "21:9" to 21f / 9)) Pill(n, f.aspect == a) { set(null, f.copy(aspect = a)) }
                    if (f.aspect != null || many) { Pill("Fill", f.fill) { set(null, f.copy(fill = true)) }; Pill("Whole picture", !f.fill) { set(null, f.copy(fill = false, straighten = 0f)) } } }
                if (f.fill) Dial("Straighten", f.straighten, -30f..30f, 0f, { "%.1f°".format(it) }, desk::settle) { v -> set("straighten", f.copy(straighten = v)) }
                Dial("Zoom", f.zoom, 1f..4f, 1f, { "%.1f×".format(it) }, desk::settle) { v -> set("frame", f.copy(zoom = v)) }
                Text("Drag the picture to move it, pinch to zoom.", color = Dim, style = MaterialTheme.typography.bodySmall)
            }
            Tool.Text -> TextTool(desk, word, onWord)
            Tool.Music -> {
                val s = movie.song
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Higher).clickable(onClick = onSong).padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(WonderIcons.MusicNote, null, tint = SongTint); Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) { Text(s?.name ?: "Choose music or a recording", color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis); Text(if (s == null) "Plays under the whole movie" else if (s.len < movie.total) "Repeats until the movie ends. Tap to change" else "Tap to change", color = Dim, style = MaterialTheme.typography.bodySmall) }
                    if (s != null) Plain(WonderIcons.Delete, "Remove the music") { desk.change { it.copy(song = null) } }
                }
                if (s != null) { Spacer(Modifier.height(8.dp)); Dial("Loudness of the music", s.volume, 0f..1f, .8f, { "${(it * 100).toInt()}%" }, desk::settle) { v -> desk.change("song") { m -> m.copy(song = m.song?.copy(volume = v)) } }
                    Dial("Sound of the video", if (movie.mute) 0f else clip.volume, 0f..2f, 1f, { "${(it * 100).toInt()}%" }, desk::settle) { v -> desk.change("volume") { m -> m.copy(mute = false, clips = m.clips.map { it.copy(volume = v) }) } } }
            }
            Tool.Fade -> Row(Modifier.padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Pill("In from black", movie.fadeIn) { desk.change { it.copy(fadeIn = !it.fadeIn) }; desk.show(0) }; Pill("Out to black", movie.fadeOut) { desk.change { it.copy(fadeOut = !it.fadeOut) } }
            }
        }
    }
}

@Composable
private fun TextTool(desk: MovieDesk, word: Int, onWord: (Int) -> Unit) {
    val movie = desk.movie; val w = movie.words.firstOrNull { it.id == word }
    fun edit(step: String?, f: (Words) -> Words) = desk.change(step) { m -> m.copy(words = m.words.map { if (it.id == word) f(it) else it }) }
    fun add() { val id = (movie.words.maxOfOrNull { it.id } ?: 0) + 1; val from = desk.pos.coerceAtMost(max(0, movie.total - 1000)); val busy = movie.wordsAt(from).size
        desk.change { it.copy(words = it.words + Words(id, "Your text", from, min(movie.total, from + 4000), y = (.82f - busy * .14f).coerceAtLeast(.15f))) }; onWord(id); if (desk.pos != from) desk.show(from) }
    if (w == null) { Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Higher).clickable { add() }.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Icon(WonderIcons.Add, null, tint = WordsTint); Spacer(Modifier.width(12.dp)); Text("Add text here", color = Ink) }
        if (movie.words.isNotEmpty()) Text("Or tap text in the picture or on the timeline to change it.", Modifier.padding(top = 8.dp), color = Dim, style = MaterialTheme.typography.bodySmall); return }
    Column(Modifier.heightIn(max = 250.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            // Chosen whole at first, so typing replaces "Your text".
            var v by remember(w.id) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue(w.text, if (w.text == "Your text") androidx.compose.ui.text.TextRange(0, w.text.length) else androidx.compose.ui.text.TextRange(w.text.length))) }
            LaunchedEffect(w.text) { if (w.text != v.text) v = v.copy(text = w.text) }
            // New text: start typing at once.
            val focus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(w.id) { if (w.text == "Your text") { delay(120); runCatching { focus.requestFocus() } } }
            OutlinedTextField(v, { n -> v = n.copy(text = n.text.take(200)); edit("text") { it.copy(text = v.text) } }, Modifier.weight(1f).focusRequester(focus), maxLines = 3, colors = OutlinedTextFieldDefaults.colors(focusedTextColor = Ink, unfocusedTextColor = Ink, cursorColor = Ink, focusedBorderColor = Dim, unfocusedBorderColor = Higher))
            Plain(WonderIcons.Delete, "Remove this text") { desk.change { m -> m.copy(words = m.words.filter { it.id != word }) }; onWord(-1) }
        }
        Row(Modifier.scrollRow(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            for (c in listOf(-1, 0xFF14171B.toInt(), 0xFFFFCF40.toInt(), 0xFFFF5A4D.toInt(), 0xFFFF7FBF.toInt(), 0xFF5AC8FA.toInt(), 0xFF57D07B.toInt())) Box(Modifier.size(30.dp).clip(CircleShape).background(Color(c)).border(if (w.color == c) 3.dp else 1.dp, if (w.color == c) Gold else Dim, CircleShape).clickable { edit(null) { it.copy(color = c) } })
            listOf("Shadow", "Outline", "Box").forEachIndexed { i, n -> Pill(n, w.style == i) { edit(null) { it.copy(style = i) } } }
        }
        Row(Modifier.scrollRow(), horizontalArrangement = Arrangement.spacedBy(8.dp)) { Pill("Whole movie", w.start == 0L && w.end >= movie.total) { edit(null) { it.copy(start = 0, end = movie.total) } }; Pill("Starts here", w.start == desk.pos) { if (desk.pos < w.end - 300) edit(null) { it.copy(start = desk.pos) } }; Pill("Ends here", w.end == desk.pos) { if (desk.pos > w.start + 300) edit(null) { it.copy(end = desk.pos) } }; Pill("Another text", false) { add() } }
        Dial("Size", w.size, .025f..0.22f, .06f, { "${(it * 1000).toInt()}" }, desk::settle) { v -> edit("size") { it.copy(size = v) } }
    }
}

/** Looks at the video's small pictures: evens out the light and gives flat colours a little life. */
private fun autoLook(list: List<Bitmap>): Look? {
    if (list.isEmpty()) return null
    val hist = IntArray(256); var n = 0; var sat = 0.0; var r = 0.0; var b = 0.0
    for (f in list.take(12)) { val px = IntArray(f.width * f.height); (if (f.config == Bitmap.Config.HARDWARE) f.copy(Bitmap.Config.ARGB_8888, false) else f).getPixels(px, 0, f.width, 0, 0, f.width, f.height)
        for (i in px.indices step 7) { val c = px[i]; val cr = c shr 16 and 255; val cg = c shr 8 and 255; val cb = c and 255; hist[(cr * 54 + cg * 183 + cb * 19) shr 8]++; n++; val hi = max(cr, max(cg, cb)); sat += if (hi == 0) 0.0 else (hi - min(cr, min(cg, cb))) / hi.toDouble(); r += cr; b += cb } }
    fun part(p: Double): Float { var a = 0; for (i in 0..255) { a += hist[i]; if (a >= n * p) return i / 255f }; return 1f }
    val dark = part(.03); val mid = part(.5); val light = part(.97); val cast = ((r - b) / n / 255).toFloat()
    return Look(brightness = ((.46f - mid) * 1.1f).coerceIn(-.3f, .45f), contrast = ((.82f - (light - dark)) * .7f).coerceIn(0f, .4f), shadows = ((.1f - dark) * 1.5f).coerceIn(0f, .2f), highlights = -((light - .93f) * 4f).coerceIn(0f, .3f),
        saturation = ((.42 - sat / n) * .6).toFloat().coerceIn(0f, .25f), warmth = (-cast * .5f).coerceIn(-.2f, .2f), sharpness = .15f)
}

@Composable
private fun SaveDialog(uri: Uri, title: String, desk: MovieDesk, safe: Boolean, onDismiss: () -> Unit, onSave: (Uri?, Boolean, Int) -> Unit) {
    val context = LocalContext.current; val p = wonderPalette(); val movie = desk.movie; val first = desk.reels[movie.clips[0].src]
    val natural = movie.size(first.w, first.h, 0).let { min(it.first, it.second) }
    val sizes = listOf(0) + listOf(2160, 1080, 720, 480).filter { it < natural }
    var short by remember { mutableIntStateOf(0) }; var sure by remember { mutableStateOf(false) }
    val original = remember(uri) { if (safe) null else Gallery.libraryUriOf(context, uri) }
    val allow = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r -> if (r.resultCode == Activity.RESULT_OK) onSave(original, false, short) }
    val (w, h) = movie.size(first.w, first.h, short)
    WonderDialog(onDismissRequest = onDismiss, title = { Text(if (sure) "Save over the original?" else "Save video") }, text = {
        if (sure) Text("“$title” is replaced by the edited video. What you cut is gone for good.")
        else Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (sizes.size > 1) Segmented(sizes.map { if (it == 0) "As filmed" else if (it == 2160) "4K" else "${it}p" }, sizes.indexOf(short).coerceAtLeast(0)) { short = sizes[it] }
            Text("$w × $h · ${clock(movie.total)}", color = p.secondaryText, style = MaterialTheme.typography.bodyMedium)
            WButton(if (safe) "Save in the Safe folder" else "Save as a new video", { onSave(null, false, short) }, Modifier.fillMaxWidth(), icon = WonderIcons.Save, kind = ButtonKind.Primary)
            if (safe || original != null) WButton("Save over the original", { sure = true }, Modifier.fillMaxWidth())
            if (safe) Text("Nothing leaves the Safe folder.", color = p.secondaryText, style = MaterialTheme.typography.bodySmall)
        }
    }, confirmButton = { if (sure) TextButton(onClick = {
        if (safe) onSave(null, true, short) else if (Overwrite.allowed(context, original!!)) onSave(original, false, short)
        else runCatching { allow.launch(IntentSenderRequest.Builder(Overwrite.request(context, original)).build()) }.onFailure { android.widget.Toast.makeText(context, "Android didn't allow writing to this file", android.widget.Toast.LENGTH_LONG).show() }
    }) { Text("Save over it", color = Color(0xFFE5483C)) } }, dismissButton = { TextButton(onClick = { if (sure) sure = false else onDismiss() }) { Text("Cancel") } })
}
