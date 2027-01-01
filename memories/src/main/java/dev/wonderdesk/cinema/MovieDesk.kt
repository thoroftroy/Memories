@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.wonderdesk.cinema

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.effect.DefaultVideoFrameProcessor
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** One of the videos in the movie, with small pictures of it for the timeline. */
class Reel(val uri: Uri, val name: String, val dur: Long, val w: Int, val h: Int, val sound: Boolean, val rate: Int, val hdr: Boolean) {
    /** Milliseconds between two pictures of [strip]. */
    val step = max(400L, dur / 40)
    val strip = mutableStateMapOf<Int, Bitmap>()
    fun near(ms: Long): Bitmap? { val k = (ms / step).toInt(); return strip[k] ?: strip.entries.minByOrNull { abs(it.key - k) }?.value }

    companion object {
        fun open(c: Context, uri: Uri, name: String): Reel? = runCatching {
            MediaMetadataRetriever().use { r ->
                r.setDataSource(c, uri)
                fun n(k: Int) = r.extractMetadata(k)?.toIntOrNull() ?: 0
                val d = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT); val turned = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
                val transfer = if (Build.VERSION.SDK_INT >= 30) n(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER) else 0
                if (d <= 0 || w <= 0 || h <= 0) null
                else Reel(uri, name, d, if (turned) h else w, if (turned) w else h, r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null, n(MediaMetadataRetriever.METADATA_KEY_BITRATE),
                    transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084)
            }
        }.getOrNull()
    }
}

/** Makes sound louder or softer, with an [envelope] over time (milliseconds since the start of the clip) for fades. */
class Gain(@Volatile var level: Float = 1f, private val envelope: ((Long) -> Float)? = null) : BaseAudioProcessor() {
    private var frames = 0L
    override fun onConfigure(f: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat { if (f.encoding != C.ENCODING_PCM_16BIT) throw AudioProcessor.UnhandledAudioFormatException(f); return f }
    override fun onFlush() { frames = 0 }
    override fun queueInput(input: ByteBuffer) {
        val n = input.remaining(); if (n == 0) return
        val out = replaceOutputBuffer(n); val ch = inputAudioFormat.channelCount; val rate = inputAudioFormat.sampleRate
        if (level == 1f && envelope == null) out.put(input) else while (input.remaining() >= ch * 2) {
            val k = level * (envelope?.invoke(frames * 1000 / rate) ?: 1f)
            repeat(ch) { out.putShort((input.short * k).toInt().coerceIn(-32768, 32767).toShort()) }; frames++
        }
        input.position(input.limit()); out.flip()
    }
}

/**
 * The editor's workbench: the movie, its undo steps, and a player that shows it. Clips play back to back from a playlist; colours, words
 * and framing are drawn by [view] and need no player at all, which is why they show at once.
 */
class MovieDesk(private val context: Context, first: Uri, private val scope: CoroutineScope) {
    val view = MovieView(context)
    val reels = mutableStateListOf<Reel>()
    var movie by mutableStateOf(Movie()); private set
    /** Where the playhead is, in the movie. */
    var pos by mutableLongStateOf(0L); private set
    var playing by mutableStateOf(false); private set
    var edits by mutableIntStateOf(0); private set
    var error by mutableStateOf<String?>(null)
    private val steps = Steps<Movie>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set

    private val gain = Gain()
    private val player: ExoPlayer = Streaming.builder(context, first).setRenderersFactory(Renderers(context, gain)).build()
    private var songPlayer: ExoPlayer? = null
    // Read by the drawing thread.
    @Volatile private var nowMovie = Movie(); @Volatile private var nowIndex = 0; @Volatile private var nowTime = 0L
    @Volatile private var frames = emptyList<Reel>()
    @Volatile var original = false; private set
    @Volatile var hideWords = false
    /** While cropping: all of the picture, with the part that is kept marked on it. */
    @Volatile var whole = false; set(v) { if (field != v) { field = v; view.requestRender() } }
    /** While an end of a clip is dragged the player shows that clip's whole video, so you can also pull it longer. */
    @Volatile private var peek: Clip? = null

    private class Want(val t: Long, val exact: Boolean, val peek: Clip?)
    private val wants = Channel<Want>(Channel.CONFLATED)
    private var shown: CompletableDeferred<Unit>? = null

    init {
        view.onSurface = { s -> player.setVideoSurface(s); if (s != null && !playing) show(pos) }
        view.shot = {
            val m = nowMovie; val c = peek ?: m.clips.getOrNull(nowIndex); val r = c?.let { frames.getOrNull(it.src) }; val f = m.clips.firstOrNull()?.let { frames.getOrNull(it.src) }
            if (c == null || r == null || f == null) null
            else if (whole && peek == null) (if (c.turn % 180 != 0) r.h to r.w else r.w to r.h).let { (w, h) -> Shot(m.copy(framing = Framing(fill = false, straighten = m.framing.straighten)), c, r.w, r.h, w, h, nowTime, original, true) }
            else m.size(f.w, f.h, 0).let { (w, h) -> Shot(m, c, r.w, r.h, w, h, if (peek != null) m.total / 2 else nowTime, original, hideWords) }
        }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(on: Boolean) { playing = on; songPlayer?.playWhenReady = on }
            override fun onRenderedFirstFrame() { shown?.complete(Unit) }
            override fun onMediaItemTransition(i: MediaItem?, why: Int) { if (peek == null) enter(player.currentMediaItemIndex) }
            override fun onPlaybackStateChanged(s: Int) { if (s == Player.STATE_ENDED && peek == null) { player.pause(); pos = movie.total; nowTime = pos } }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { error = "This part of the video can't be played: " + (e.cause?.message ?: e.errorCodeName) }
        })
        // One seek at a time, always to the newest place asked for: dragging stays quick instead of queueing up.
        scope.launch {
            for (w in wants) {
                val done = CompletableDeferred<Unit>(); shown = done
                player.setSeekParameters(if (w.exact) SeekParameters.EXACT else SeekParameters.CLOSEST_SYNC)
                val p = w.peek
                if (p != null) {
                    if (peek?.id != p.id) { peek = p; player.setMediaItem(Streaming.item(reels[p.src].uri)); player.prepare() }
                    peek = p; player.seekTo(w.t)
                } else { val m = movie; if (m.clips.isEmpty()) continue; if (peek != null) { peek = null; playlist(w.t) } else m.indexAt(w.t).let { i -> player.seekTo(i, m.sourceTime(i, w.t) - m.clips[i].start) } }
                withTimeoutOrNull(if (w.exact) 700L else 300L) { done.await() }
                if (w.exact) kotlinx.coroutines.yield()
            }
        }
    }

    suspend fun add(uri: Uri, name: String, at: Int? = null): Boolean {
        val r = withContext(Dispatchers.IO) { Reel.open(context, uri, name) } ?: return false
        reels += r; frames = reels.toList()
        val firstOne = movie.clips.isEmpty()
        if (firstOne) put(Movie().add(0, r.dur)) else change { it.add(reels.lastIndex, r.dur, at ?: it.clips.size) }
        pictures(r); return true
    }

    private fun pictures(r: Reel) = scope.launch(Dispatchers.IO) {
        runCatching { MediaMetadataRetriever().use { m ->
            m.setDataSource(context, r.uri); val n = (r.dur / r.step).toInt()
            // Far apart first, so the whole timeline has something soon.
            for (k in listOf(8, 4, 2, 1).flatMap { g -> (0..n step g).toList() }.distinct()) {
                if (!isActive) return@use
                runCatching { m.getScaledFrameAtTime(k * r.step * 1000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 144, 144) }.getOrNull()?.let { b -> withContext(Dispatchers.Main) { r.strip[k] = b } }
            }
        } }
    }

    /** Changes the movie. Changes with the same [step] name in a row are one undo step until [settle]. */
    fun change(step: String? = null, f: (Movie) -> Movie) { val was = movie; val n = f(was); if (n == was) return; steps.changed(was, step); edits++; put(n) }
    fun settle() = steps.settle()
    fun undo() { steps.undo(movie)?.let { edits++; put(it) } }
    fun redo() { steps.redo(movie)?.let { edits++; put(it) } }

    private fun put(n: Movie) {
        val was = movie; movie = n; nowMovie = n; canUndo = steps.canUndo; canRedo = steps.canRedo
        fun cuts(m: Movie) = m.clips.map { Triple(it.src, it.start, it.end) }
        if (peek == null && cuts(was) != cuts(n)) { val at = pos.coerceIn(0, max(0, n.total - 1)); val go = player.playWhenReady && was.clips.isNotEmpty(); player.pause(); playlist(at); player.playWhenReady = go }
        else if (peek == null && was.clips.map { it.speed } != n.clips.map { it.speed }) { val i = nowIndex.coerceAtMost(n.clips.lastIndex); pos = n.startOf(i) + ((player.currentPosition) / n.clips[i].speed).toLong() }
        if (peek == null) enter(nowIndex)
        if (was.song?.uri != n.song?.uri) { songPlayer?.release(); songPlayer = n.song?.let { s -> ExoPlayer.Builder(context).build().apply { setMediaItem(MediaItem.fromUri(s.uri)); repeatMode = Player.REPEAT_MODE_ONE; prepare(); playWhenReady = playing } }; followSong(true) }
        nowTime = pos; levels(); view.requestRender()
    }

    private fun playlist(at: Long) {
        val m = movie; if (m.clips.isEmpty()) return
        val i = m.indexAt(at); nowIndex = i; pos = at; nowTime = at
        player.setMediaItems(m.clips.map { c -> Streaming.item(reels[c.src].uri).buildUpon().setMediaId(c.id.toString()).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(c.start).setEndPositionMs(c.end).build()).build() }, i, m.sourceTime(i, at) - m.clips[i].start)
        player.prepare(); enter(i)
    }

    /** The clip that plays now has its own speed and loudness. */
    private fun enter(i: Int) {
        val c = movie.clips.getOrNull(i) ?: return; nowIndex = i
        if (player.playbackParameters.speed != c.speed) player.setPlaybackSpeed(c.speed)
        gain.level = if (movie.mute) 0f else c.volume
        view.requestRender()
    }
    private fun levels() { val f = movie.fadeAt(pos); player.volume = f; songPlayer?.volume = ((movie.song?.volume ?: 0f) * f).coerceIn(0f, 1f) }
    private fun followSong(force: Boolean) { val s = movie.song ?: return; val p = songPlayer ?: return; if (s.len <= 0) return; val want = pos % s.len; if (force || abs(p.currentPosition - want) > 220 && abs(p.currentPosition - want) < s.len - 220) p.seekTo(want) }

    /** Called for every frame on screen while playing. */
    fun tick() {
        if (!playing || peek != null) return
        val i = player.currentMediaItemIndex; val c = movie.clips.getOrNull(i) ?: return
        if (i != nowIndex) enter(i)
        pos = (movie.startOf(i) + (player.currentPosition / c.speed).toLong()).coerceIn(0, movie.total); nowTime = pos; levels(); followSong(false)
        if (movie.words.isNotEmpty() || movie.fadeIn || movie.fadeOut) view.requestRender()
    }

    /** Moves the playhead. While a finger drags, [exact] is false: the nearest picture that comes quickly. */
    fun show(t: Long, exact: Boolean = true) {
        if (movie.clips.isEmpty()) return
        pos = t.coerceIn(0, movie.total); nowTime = pos
        if (peek == null) { val i = movie.indexAt(pos); if (i != nowIndex) enter(i) }
        wants.trySend(Want(min(pos, max(0, movie.total - 1)), exact, null)); levels(); if (exact) followSong(true); view.requestRender()
    }
    /** Shows [clip]'s video at [sourceMs], also outside the piece that is used. [show] ends it. */
    fun peekAt(clip: Clip, sourceMs: Long) { player.pause(); wants.trySend(Want(sourceMs, false, clip)) }

    fun toggle() {
        if (player.playWhenReady && player.playbackState != Player.STATE_ENDED) player.pause()
        else { if (pos >= movie.total - 40) show(0); else followSong(true); if (player.playbackState == Player.STATE_IDLE) player.prepare(); player.play() }
    }
    fun pause() = player.pause()
    fun compare(on: Boolean) { original = on; view.requestRender() }
    /** One picture back or forward. */
    fun nudge(by: Int) { pause(); show(pos + by * 34L) }

    fun free() { wants.close(); view.shot = null; player.release(); songPlayer?.release(); view.free() }

    /** Shows phone HDR video in normal colours, as the export writes it, and lets a clip be louder than it was filmed. */
    private class Renderers(c: Context, private val gain: Gain) : DefaultRenderersFactory(c) {
        override fun buildAudioSink(c: Context, float: Boolean, params: Boolean): AudioSink = DefaultAudioSink.Builder(c).setAudioProcessors(arrayOf(gain)).build()
        override fun buildVideoRenderers(c: Context, mode: Int, pick: MediaCodecSelector, fallback: Boolean, h: Handler, l: VideoRendererEventListener, joining: Long, out: ArrayList<Renderer>) {
            out += object : MediaCodecVideoRenderer(c, pick, joining, true, h, l, 50) {
                override fun getMediaFormat(f: Format, mime: String, max: CodecMaxValues, rate: Float, noPost: Boolean, tunnel: Int): MediaFormat = super.getMediaFormat(f, mime, max, rate, noPost, tunnel).apply {
                    if (Build.VERSION.SDK_INT >= 31 && ColorInfo.isTransferHdr(f.colorInfo)) setInteger(MediaFormat.KEY_COLOR_TRANSFER_REQUEST, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
                }
            }
        }
    }
}

/** Writes the movie to a file. Start it on the main thread; one at a time. */
object MovieExport {
    private var running: Transformer? = null

    /** Returns how far it is, in percent (-1: not known yet). [onDone] gets the file or what went wrong. */
    fun start(c: Context, m: Movie, reels: List<Reel>, short: Int, out: File, onDone: (Result<File>) -> Unit): () -> Int {
        require(m.clips.isNotEmpty()) { "There is nothing in the movie" }
        val first = reels[m.clips[0].src]; val (w, h) = m.size(first.w, first.h, short); val total = m.total
        val sound = !m.mute && m.clips.any { reels[it.src].sound && it.volume > 0f }
        val items = m.clips.mapIndexed { i, k ->
            val r = reels[k.src]; val from = m.startOf(i)
            val audio = ArrayList<AudioProcessor>(); val video = ArrayList<androidx.media3.common.Effect>()
            if (abs(k.speed - 1f) > .01f) {
                // The pictures follow in [MovieEffect]. The voice keeps its pitch.
                audio += androidx.media3.common.audio.SonicAudioProcessor().apply { setSpeed(k.speed) }
            }
            if (k.volume != 1f || m.fadeIn || m.fadeOut) audio += Gain(k.volume) { ms -> m.fadeAt(from + ms) }
            video += MovieEffect(m, i, r.w, r.h, w, h)
            val item = MediaItem.Builder().setUri(r.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setStartPositionMs(k.start).setEndPositionMs(k.end).build()).build()
            EditedMediaItem.Builder(item).setRemoveAudio(!sound).setEffects(Effects(audio, video)).build()
        }
        val rows = arrayListOf(EditedMediaItemSequence(items))
        m.song?.takeIf { it.volume > 0f && it.len > 0 }?.let { s ->
            var at = 0L; val parts = ArrayList<EditedMediaItem>()
            while (at < total && parts.size < 400) {
                val from = at; val n = min(s.len, total - at)
                parts += EditedMediaItem.Builder(MediaItem.Builder().setUri(s.uri).setClippingConfiguration(MediaItem.ClippingConfiguration.Builder().setEndPositionMs(n).build()).build())
                    .setRemoveVideo(true).setEffects(Effects(listOf(Gain(s.volume) { ms -> m.fadeAt(from + ms) }), emptyList())).build()
                at += n
            }
            rows += EditedMediaItemSequence(parts)
        }
        val movie = Composition.Builder(rows).apply {
            if (sound && m.clips.any { !reels[it.src].sound }) experimentalSetForceAudioTrack(true)
            if (Build.VERSION.SDK_INT >= 29 && m.clips.any { reels[it.src].hdr }) setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }.build()
        // At least as good as the video it came from, for its size.
        val dots = w.toDouble() * h; val rate = max(dots * 30 * .16, m.clips.maxOf { reels[it.src].let { r -> r.rate * min(1.0, dots / (r.w.toDouble() * r.h)) } }).coerceIn(1_000_000.0, 80_000_000.0).toInt()
        val t = Transformer.Builder(c)
            .setVideoFrameProcessorFactory(DefaultVideoFrameProcessor.Factory.Builder().setSdrWorkingColorSpace(DefaultVideoFrameProcessor.WORKING_COLOR_SPACE_ORIGINAL).build())
            .setEncoderFactory(DefaultEncoderFactory.Builder(c).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(rate).build()).setEnableFallback(true).build())
            .addListener(object : Transformer.Listener {
                override fun onCompleted(x: Composition, r: ExportResult) { running = null; onDone(Result.success(out)) }
                override fun onError(x: Composition, r: ExportResult, e: ExportException) { running = null; onDone(Result.failure(Exception(why(e), e))) }
            }).build()
        cancel(); running = t; out.delete(); t.start(movie, out.path)
        val holder = ProgressHolder()
        return { if (running === t && t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) holder.progress else -1 }
    }
    private fun why(e: ExportException) = when (e.errorCode) {
        ExportException.ERROR_CODE_IO_FILE_NOT_FOUND, ExportException.ERROR_CODE_IO_NO_PERMISSION, ExportException.ERROR_CODE_IO_UNSPECIFIED -> "One of the videos can't be read any more"
        ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED -> "This phone can't write a video of this size. Choose a smaller one"
        ExportException.ERROR_CODE_MUXING_TIMEOUT -> "The phone stopped writing the video. Close other apps or choose a smaller size, and try again"
        else -> e.cause?.message ?: e.message ?: e.errorCodeName
    }
    fun cancel() { running?.let { runCatching { it.cancel() } }; running = null }
}
