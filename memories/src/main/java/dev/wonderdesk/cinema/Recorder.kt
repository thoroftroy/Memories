package dev.wonderdesk.cinema

import dev.wonderdesk.memories.R

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.File
import java.nio.ByteBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** How a recording is made. Saved by the Record tab, read by the service and the quick tile. */
data class CaptureConfig(
    val scalePct: Int = 75,
    val fps: Int = 30,
    val mbps: Int = 8,
    /** 0 none, 1 microphone, 2 sound playing on the phone */
    val audio: Int = 0,
    /** Seconds kept in the silent buffer in clip mode, and how far back a clip reaches. */
    val bufferSec: Int = 15,
    val clipMode: Boolean = false,
) {
    fun save(c: Context) {
        c.getSharedPreferences("cinema", Context.MODE_PRIVATE).edit().putInt("rec_scale", scalePct).putInt("rec_fps", fps).putInt("rec_mbps", mbps)
            .putInt("rec_audio", audio).putInt("rec_buffer", bufferSec).putBoolean("rec_clip", clipMode).apply()
    }
    companion object {
        fun load(c: Context): CaptureConfig {
            val p = c.getSharedPreferences("cinema", Context.MODE_PRIVATE)
            return CaptureConfig(p.getInt("rec_scale", 75).let { if (it == 80) 75 else it }, p.getInt("rec_fps", 30), p.getInt("rec_mbps", 8).let { if (it == 6) 8 else it },   // 80 and 6 were the defaults once, and not among the choices
                 p.getInt("rec_audio", 0),
                p.getInt("rec_buffer", 15).coerceIn(3, 60), p.getBoolean("rec_clip", false))
        }
    }
}

/** What the Record tab and the quick tile show. */
object RecorderState {
    var running by mutableStateOf(false)
    var clipMode by mutableStateOf(false)
    /** True while a real recording is being written (always in normal mode, only after Clip in clip mode). */
    var writing by mutableStateOf(false)
    var saved by mutableIntStateOf(0)
    var lastSaved by mutableStateOf<Uri?>(null)
    var message by mutableStateOf("")
    var startedAt by mutableStateOf(0L)
    var savingNow by mutableStateOf(false)
}

/** The screen as it is held now. [x] and [y] can lag behind a turn; the screen's own shape and [rotation] don't. */
fun screenShape(x: Int, y: Int, ownW: Int, ownH: Int, rotation: Int): Pair<Int, Int> {
    val wide = if (rotation % 2 == 0) ownW > ownH else ownH > ownW
    return if (ownW != ownH && x != y && (x > y) != wide) y to x else x to y
}

/** The size of a recording's picture. */
fun recordSize(x: Int, y: Int, ownW: Int, ownH: Int, rotation: Int, pct: Int): Pair<Int, Int> {
    val (w, h) = screenShape(x, y, ownW, ownH, rotation)
    return ((w * pct / 100) and 1.inv()).coerceAtLeast(144) to ((h * pct / 100) and 1.inv()).coerceAtLeast(144)
}

private class Sample(val video: Boolean, val data: ByteArray, val ptsUs: Long, val key: Boolean)

/**
 * Screen capture pipeline. The screen goes into an H.264 encoder, sound into an AAC encoder, and the
 * encoded pieces go either into a rolling buffer (clip mode, nothing is kept beyond the last few seconds)
 * or into an MP4 file. Pressing Clip copies the buffer from a few seconds ago into a new file and keeps
 * writing until you stop, then goes back to the silent buffer.
 */
class ScreenCapture(
    private val ctx: Context,
    private val projection: MediaProjection,
    private val cfg: CaptureConfig,
    /** The recording broke off by itself (the encoder or the storage gave up). */
    private val onBroken: (String) -> Unit = {},
) {
    private val lock = Any()
    private val ring = ArrayDeque<Sample>()
    /** Bytes held in [ring]. The buffer lives in the app's memory, so it is capped by size as well as by seconds. */
    private var ringBytes = 0L
    private val maxRingBytes = minOf(64L * 1024 * 1024, Runtime.getRuntime().maxMemory() / 4)
    private var muxer: MediaMuxer? = null
    private var outFile: File? = null
    private var vTrack = -1
    private var aTrack = -1
    private var vFormat: MediaFormat? = null
    private var aFormat: MediaFormat? = null
    private var wantRecording = false
    private var recording = false
    private var needKey = true
    private var base = -1L
    private var preUs = 0L
    @Volatile private var running = false

    @Volatile private var venc: MediaCodec? = null
    private var aenc: MediaCodec? = null
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private var vThread: Thread? = null
    private var aThread: Thread? = null

    /**
     * Clip mode with the screen off: there is nothing new to keep, yet the encoder would go on repeating the last
     * picture several times a second for as long as the phone sleeps. Pause it, and ask for a clean frame on waking
     * so a clip can start right away. A clip being saved keeps going.
     */
    fun screenOn(on: Boolean) {
        if (!cfg.clipMode) return
        if (!on && synchronized(lock) { recording }) return
        val e = venc ?: return
        if (!on) mixer?.paused = true
        synchronized(lock) {
            asleep = !on
            // What was kept before the screen went off is from another moment: a clip saved now must not jump across the gap.
            if (on && !recording && !wantRecording) { ring.clear(); ringBytes = 0 }
        }
        runCatching { e.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_SUSPEND, if (on) 0 else 1); if (on) putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        if (on) mixer?.let { it.paused = false; it.again() }
    }

    private var size = 0 to 0
    private val dpi = ctx.resources.displayMetrics.densityDpi
    /** One turn or stop at a time. */
    private val turning = Any()
    private var fileAt = 0L
    private var fromBuffer = false

    private var mixer: ScreenMixer? = null
    private fun shapeNow(): Pair<Int, Int> {
        val d = ctx.getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY); val real = android.graphics.Point()
        @Suppress("DEPRECATION") d.getRealSize(real)
        return screenShape(real.x, real.y, d.mode.physicalWidth, d.mode.physicalHeight, d.rotation)
    }

    /**
     * The phone was turned. A video has one shape from start to end, so clip mode, left on for hours, kept the shape of the moment it was
     * turned on, and every clip made the other way up came out small between black bars. Now the silent buffer starts again in the new
     * shape. So does a recording that has only just begun; one that is well under way keeps its shape.
     */
    fun turned() = synchronized(turning) {
        val mix = mixer ?: return@synchronized
        if (!running || asleep) return@synchronized
        val shape = shapeNow(); val now = recordSize(shape.first, shape.second, shape.first, shape.second, 0, cfg.scalePct)
        // Whatever becomes of the video's shape, the screen is drawn whole and in the middle.
        mix.screen(shape.first, shape.second)
        if (now == size) return@synchronized
        val old = venc ?: return@synchronized; val oldSurface = surface; val oldThread = vThread
        fun wellUnderWay(ms: Long) = recording && (fromBuffer || android.os.SystemClock.elapsedRealtime() - fileAt > ms)
        if (synchronized(lock) { wellUnderWay(2_500) }) return@synchronized
        val enc = encoder(now.first, now.second); val s = enc.createInputSurface(); enc.start()
        val taken = synchronized(lock) {
            // A clip may have been started in the meantime: that one keeps the old shape.
            if (wellUnderWay(4_000)) false else {
                if (recording) { runCatching { muxer?.stop() }; runCatching { muxer?.release() }; muxer = null; outFile?.delete(); outFile = null; recording = false; wantRecording = true; preUs = 0 }
                ring.clear(); ringBytes = 0; vFormat = null; venc = enc; surface = s; size = now; true
            }
        }
        if (!taken) { runCatching { enc.stop() }; enc.release(); s.release(); return@synchronized }
        vThread = Thread({ drainLoop(enc, true) }, "cinema-rec-video").also { it.start() }
        mix.to(s, now.first, now.second)
        runCatching { oldThread?.join(1000) }
        runCatching { old.stop() }; runCatching { old.release() }; runCatching { oldSurface?.release() }
    }

    fun start() {
        val shape = shapeNow(); size = recordSize(shape.first, shape.second, shape.first, shape.second, 0, cfg.scalePct); val (w, h) = size
        val enc = encoder(w, h)
        val s = enc.createInputSurface(); surface = s
        enc.start()
        venc = enc
        running = true
        val side = maxOf(w, h); val mix = ScreenMixer(side); mixer = mix
        mix.screen(shape.first, shape.second); mix.to(s, w, h)
        display = projection.createVirtualDisplay("WonderdeskCinemaRecorder", side, side, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, mix.input, null, null)
        vThread = Thread({ drainLoop(enc, true) }, "cinema-rec-video").also { it.start() }
        if (cfg.audio != 0) runCatching { startAudio() }.onFailure { RecorderState.message = "Sound could not be captured, recording video only" ; cfgAudioFailed() }
        if (!cfg.clipMode) beginRecording(0)
    }

    private fun encoder(w: Int, h: Int): MediaCodec {
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, cfg.mbps * 1_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, cfg.fps)
            // Clips need a clean frame every second to start from; a normal recording can use fewer.
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (cfg.clipMode) 1 else 2)
            // Steady quality at a lower cost, and let the phone encode at its own relaxed pace instead of racing.
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            setInteger(MediaFormat.KEY_PRIORITY, 1)
            // A still screen produces no new frames; repeat the last one a few times a second so the video never stalls,
            // instead of re-encoding it at the full frame rate (which keeps the phone busy and warm for nothing).
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 250_000L)
            // Say plainly what the picture is (normal SDR colour, the usual video range) so no phone or player guesses wrong.
            // Without this, recordings from phones with wide-colour or HDR screens could come out far too dark.
            setInteger(MediaFormat.KEY_COLOR_STANDARD, MediaFormat.COLOR_STANDARD_BT709)
            setInteger(MediaFormat.KEY_COLOR_RANGE, MediaFormat.COLOR_RANGE_LIMITED)
            setInteger(MediaFormat.KEY_COLOR_TRANSFER, MediaFormat.COLOR_TRANSFER_SDR_VIDEO)
            setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileHigh)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        // If this phone's encoder refuses the extra colour and profile hints, fall back to the plain settings rather than not recording.
        try { enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE) } catch (e: Exception) {
            enc.reset()
            enc.configure(MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, cfg.mbps * 1_000_000); setInteger(MediaFormat.KEY_FRAME_RATE, cfg.fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, if (cfg.clipMode) 1 else 2)
            }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        }
        return enc
    }

    /** If audio failed to start the muxer must not wait for an audio track forever. */
    private var audioFailed = false
    private fun cfgAudioFailed() { synchronized(lock) { audioFailed = true; startMuxerIfReady() } }

    @SuppressLint("MissingPermission")
    private fun startAudio() {
        val rate = 44100
        val ch = AudioFormat.CHANNEL_IN_STEREO
        val enc = AudioFormat.ENCODING_PCM_16BIT
        val minBuf = AudioRecord.getMinBufferSize(rate, ch, enc).coerceAtLeast(16384)
        val format = AudioFormat.Builder().setEncoding(enc).setSampleRate(rate).setChannelMask(ch).build()
        val rec = if (cfg.audio == 2) {
            val pc = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build()
            AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(minBuf * 2).setAudioPlaybackCaptureConfig(pc).build()
        } else {
            AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC).setAudioFormat(format).setBufferSizeInBytes(minBuf * 2).build()
        }
        val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, 2).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
        aenc = codec
        rec.startRecording()
        aThread = Thread({ audioLoop(rec, codec) }, "cinema-rec-audio").also { it.start() }
    }

    private fun audioLoop(rec: AudioRecord, codec: MediaCodec) {
        val buf = ByteArray(8192)
        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { try { Thread.sleep(10) } catch (_: InterruptedException) { break }; continue }
                val ptsUs = System.nanoTime() / 1000 - (n / 4) * 1_000_000L / 44100
                val ii = codec.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val ib = codec.getInputBuffer(ii)!!
                    ib.clear(); ib.put(buf, 0, n)
                    codec.queueInputBuffer(ii, 0, n, ptsUs, 0)
                }
                drainOnce(codec, false, info, 0)
            }
        } catch (_: Exception) {
        } finally {
            runCatching { rec.stop() }; runCatching { rec.release() }
        }
    }

    private fun drainLoop(codec: MediaCodec, video: Boolean) {
        val info = MediaCodec.BufferInfo()
        try {
            while (running && (!video || codec === venc)) {
                if (drainOnce(codec, video, info, 10_000)) break
            }
        } catch (e: Exception) {
            // Without the picture nothing is being recorded any more: say so instead of looking busy for ever.
            if (running && video && codec === venc) onBroken("Android's video encoder stopped")
        }
    }

    /** Pulls every finished piece out of a codec. Returns true when the stream has ended. */
    private fun drainOnce(codec: MediaCodec, video: Boolean, info: MediaCodec.BufferInfo, timeoutUs: Long): Boolean {
        while (true) {
            val i = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                i == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) {
                    if (video && codec !== venc) return true
                    if (video) vFormat = codec.outputFormat else aFormat = codec.outputFormat
                    startMuxerIfReady()
                }
                i >= 0 -> {
                    val out = codec.getOutputBuffer(i)
                    if (out != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        val bytes = ByteArray(info.size)
                        out.position(info.offset); out.limit(info.offset + info.size); out.get(bytes)
                        synchronized(lock) { if (!video || codec === venc) onSample(Sample(video, bytes, info.presentationTimeUs, (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0)) }
                    }
                    codec.releaseOutputBuffer(i, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return true
                }
            }
        }
    }

    @Volatile private var asleep = false

    private fun onSample(s: Sample) = synchronized(lock) {
        if (recording) writeSample(s) else if (asleep && !wantRecording) return@synchronized else { ring.addLast(s); ringBytes += s.data.size; if (!wantRecording) prune(s.ptsUs) }
    }

    /** Drops old pieces but always keeps a whole picture group, so a saved clip starts on a clean frame. */
    private fun prune(newest: Long) {
        val keepFrom = newest - cfg.bufferSec * 1_000_000L
        val k = ring.indexOfLast { it.video && it.key && it.ptsUs <= keepFrom }
        if (k > 0) repeat(k) { ringBytes -= ring.removeFirst().data.size }
        // Over the size cap (a very busy screen at a high bit rate): drop whole picture groups from the front.
        while (ringBytes > maxRingBytes) {
            val next = (1 until ring.size).firstOrNull { ring[it].video && ring[it].key } ?: break
            repeat(next) { ringBytes -= ring.removeFirst().data.size }
        }
    }

    /** Saves the last [sec] seconds from the buffer as a file right now, while the buffer keeps filling (nothing after the tap). */
    fun saveBuffer(sec: Int): File? {
        val (snap, vf, af) = synchronized(lock) {
            if (recording || wantRecording) return null
            Triple(ring.toList(), vFormat ?: return null, aFormat)
        }
        val newest = snap.lastOrNull()?.ptsUs ?: return null
        val want = newest - sec * 1_000_000L
        var start = snap.indexOfLast { it.video && it.key && it.ptsUs <= want }
        if (start < 0) start = snap.indexOfFirst { it.video && it.key }
        if (start < 0) return null
        val f = File(ctx.cacheDir, "snap-${System.currentTimeMillis()}.mp4")
        val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        return try {
            val vt = m.addTrack(vf); val at = af?.let { m.addTrack(it) } ?: -1
            m.start()
            val base = snap[start].ptsUs
            val info = MediaCodec.BufferInfo()
            for (i in start until snap.size) {
                val x = snap[i]
                if (x.ptsUs < base) continue
                val t = if (x.video) vt else at
                if (t < 0) continue
                info.set(0, x.data.size, x.ptsUs - base, if (x.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                m.writeSampleData(t, ByteBuffer.wrap(x.data), info)
            }
            m.stop(); f
        } catch (e: Exception) { f.delete(); null } finally { runCatching { m.release() } }
    }

    /** Starts writing a file. [preSec] seconds before now come from the silent buffer. */
    fun beginRecording(preSec: Int) {
        synchronized(lock) {
            if (recording || wantRecording) return
            wantRecording = true
            preUs = preSec * 1_000_000L
            startMuxerIfReady()
        }
    }

    private fun startMuxerIfReady() {
        if (!wantRecording || recording) return
        // What Clip promises is shown at once, also in the moment before the encoder has said what its picture looks like.
        val vf = vFormat ?: return
        if (cfg.audio != 0 && aFormat == null && !audioFailed) return
        val f = File(ctx.cacheDir, "rec-${System.currentTimeMillis()}.mp4")
        val m = MediaMuxer(f.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        vTrack = m.addTrack(vf)
        aTrack = aFormat?.let { m.addTrack(it) } ?: -1
        m.start()
        muxer = m; outFile = f; base = -1; needKey = true; fileAt = android.os.SystemClock.elapsedRealtime(); fromBuffer = preUs > 0
        val newest = ring.lastOrNull()?.ptsUs ?: 0L
        val want = newest - preUs
        var start = ring.indexOfLast { it.video && it.key && it.ptsUs <= want }
        if (start < 0) start = ring.indexOfFirst { it.video && it.key }
        recording = true
        if (start >= 0) for (i in start until ring.size) writeSample(ring[i])
        ring.clear(); ringBytes = 0
        RecorderState.writing = true
    }

    private fun writeSample(s: Sample) {
        val m = muxer ?: return
        if (s.video) {
            if (needKey) {
                if (!s.key) return
                needKey = false
                if (base < 0 || s.ptsUs < base) base = s.ptsUs
            }
        } else if (base < 0 || s.ptsUs < base) return
        val track = if (s.video) vTrack else aTrack
        if (track < 0) return
        val info = MediaCodec.BufferInfo()
        info.set(0, s.data.size, s.ptsUs - base, if (s.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        runCatching { m.writeSampleData(track, ByteBuffer.wrap(s.data), info) }
            .onSuccess { misses = 0 }.onFailure { if (++misses == 30) onBroken("The file couldn't be written. Is the phone full?") }
    }
    private var misses = 0

    /** Closes the current file and returns it. In clip mode the buffer starts filling again. */
    fun endRecording(): File? = synchronized(lock) {
        wantRecording = false
        val m = muxer ?: return null
        runCatching { m.stop() }
        runCatching { m.release() }
        muxer = null; recording = false
        val f = outFile; outFile = null
        RecorderState.writing = false
        f
    }

    fun stop(): File? = synchronized(turning) {
        running = false
        runCatching { venc?.signalEndOfInputStream() }
        runCatching { vThread?.join(1500) }
        runCatching { aThread?.join(1500) }
        val f = endRecording()
        RecorderState.writing = false
        runCatching { display?.release() }
        runCatching { mixer?.close() }; mixer = null
        runCatching { surface?.release() }
        runCatching { venc?.stop() }; runCatching { venc?.release() }
        runCatching { aenc?.stop() }; runCatching { aenc?.release() }
        runCatching { projection.stop() }
        ring.clear(); ringBytes = 0
        f
    }
}

/** Foreground service that owns the capture. Controlled from the Record tab, the notification and the quick tile. */
class RecorderService : Service() {
    private var capture: ScreenCapture? = null
    private var projection: MediaProjection? = null
    private var cfg = CaptureConfig()
    val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        live = this
        if (intent?.action == ACTION_START) begin(intent) else act(intent?.action)
        return START_NOT_STICKY
    }

    /** A button was pressed, on whichever of the places that have them. Main thread. */
    fun act(action: String?) {
        // Asked to do something with nothing being recorded (Android had closed Memories): tell everyone the truth and go.
        if (capture == null) { if (!RecorderState.savingNow) { RecorderState.running = false; RecorderState.writing = false; tellLauncher(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf() }; return }
        when (action) {
            ACTION_CLIP -> capture?.let { c -> if (cfg.clipMode && !RecorderState.writing) { c.beginRecording(cfg.bufferSec); RecorderState.startedAt = System.currentTimeMillis(); refreshNotice() } }
            ACTION_END_CLIP -> endClip()
            ACTION_SNAP -> snap()
            ACTION_STOP -> shutDown()
        }
    }

    private fun begin(intent: Intent) {
        // One at a time; whoever asked sees the one that is running.
        if (capture != null) { tellLauncher(); return }
        cfg = CaptureConfig.load(this)
        val types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or (if (cfg.audio == 1) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0)
        ensureChannel()
        // Guarded: if Android refuses (the app left the screen too early, or the screen permission lapsed), say so
        // instead of closing the app.
        if (runCatching { ServiceCompat.startForeground(this, NOTE_ID, notice(), types) }.isFailure) {
            fail("Android didn't let the recording start. Open Memories and try again."); return
        }
        @Suppress("DEPRECATION") val data = intent.getParcelableExtra<Intent>("data")
        val code = intent.getIntExtra("code", 0)
        if (data == null) { fail("Recording was not allowed"); return }
        val mpm = getSystemService(MediaProjectionManager::class.java)
        val proj = runCatching { mpm.getMediaProjection(code, data) }.getOrNull() ?: run { fail("Android did not hand over the screen"); return }
        proj.registerCallback(object : MediaProjection.Callback() { override fun onStop() { main.post { shutDown() } } }, main)
        projection = proj
        try {
            val cap = ScreenCapture(this, proj, cfg) { why -> main.post { if (capture != null) { Toast.makeText(this, "Recording stopped: $why", Toast.LENGTH_LONG).show(); RecorderState.message = "Recording stopped: $why"; shutDown() } } }
            capture = cap
            cap.start()
        } catch (e: Exception) {
            capture?.let { c -> Thread { runCatching { c.stop() } }.start() }; capture = null
            fail("Could not start recording: ${e.message ?: e.javaClass.simpleName}"); return
        }
        RecorderState.running = true; RecorderState.clipMode = cfg.clipMode; RecorderState.startedAt = System.currentTimeMillis(); RecorderState.message = ""
        if (cfg.clipMode && screenWatch == null) screenWatch = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { capture?.screenOn(i.action == Intent.ACTION_SCREEN_ON); if (i.action == Intent.ACTION_SCREEN_ON) main.postDelayed(turn, 250) }
        }.also { r -> runCatching { registerReceiver(r, android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON) }) } }
        runCatching { getSystemService(DisplayManager::class.java).registerDisplayListener(turnWatch, main) }
        refreshNotice()
        announce()
    }

    private fun fail(msg: String) {
        RecorderState.message = msg; RecorderState.running = false; tellLauncher()
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        runCatching { projection?.stop() }
        stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    /** "Save the last N seconds": a finished file at once, and clip mode carries on watching. */
    private fun snap() {
        val cap = capture ?: return
        if (!cfg.clipMode || RecorderState.writing) return
        Thread {
            val f = runCatching { cap.saveBuffer(cfg.bufferSec) }.getOrNull()
            if (f != null) save(f, "Clip", then = { refreshNotice() })
            else main.post { Toast.makeText(this, "Nothing to save yet: the buffer is still filling", Toast.LENGTH_SHORT).show() }
        }.start()
    }

    private fun endClip() {
        val cap = capture ?: return
        if (!cfg.clipMode) { shutDown(); return }
        val f = cap.endRecording() ?: return
        save(f, "Clip", then = { refreshNotice() })
    }

    private fun shutDown() {
        val cap = capture
        capture = null
        RecorderState.running = false; RecorderState.savingNow = cap != null; tellLauncher()
        if (cap == null) { stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return }
        // Android's encoder can hang while closing. Whatever happens, the recorder is free again after a while.
        main.postDelayed({ if (RecorderState.savingNow && capture == null) finish() }, 45_000)
        Thread {
            val f = runCatching { cap.stop() }.getOrNull()
            if (f != null) save(f, if (cfg.clipMode) "Clip" else "Screen recording", then = { finish() }) else main.post { RecorderState.savingNow = false; finish() }
        }.start()
    }

    private fun finish() {
        // A new recording may have begun while the last one was being saved: that one keeps the service.
        RecorderState.savingNow = false; if (capture != null) { tellLauncher(); return }
        tellLauncher(); stopForeground(STOP_FOREGROUND_REMOVE); stopSelf()
    }

    private fun save(file: File, kind: String, then: () -> Unit) {
        Thread {
            val name = "$kind ${SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date())}.mp4"
            val uri = runCatching { Videos.publish(this, file, name, false) }.getOrNull()
            file.delete()
            main.post {
                if (uri != null) { RecorderState.saved++; RecorderState.lastSaved = uri; savedAt = System.currentTimeMillis(); tellLauncher(); Toast.makeText(this, "$kind saved to Movies/Cinema", Toast.LENGTH_SHORT).show() }
                else Toast.makeText(this, "Couldn't save the recording", Toast.LENGTH_LONG).show()
                then()
            }
        }.start()
    }

    private fun ensureChannel() = ensureChannels(this)

    private fun action(label: String, act: String, req: Int): NotificationCompat.Action {
        val pi = PendingIntent.getService(this, req, Intent(this, RecorderService::class.java).setAction(act), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return NotificationCompat.Action.Builder(0, label, pi).build()
    }

    private fun openRecordTab() = PendingIntent.getActivity(this, 7, Intent(this, MainActivity::class.java).putExtra("tab", "record").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** A short heads-up when recording begins, so it is obvious that something is capturing the screen and how to manage it. */
    private fun announce() {
        val clip = CaptureConfig.load(this).clipMode
        val b = NotificationCompat.Builder(this, ALERT_CHANNEL).setSmallIcon(R.drawable.ic_tile_record).setGroup("rec-alert").setAutoCancel(true).setTimeoutAfter(7000)
            .setCategory(NotificationCompat.CATEGORY_STATUS).setPriority(NotificationCompat.PRIORITY_HIGH).setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentTitle(if (clip) "Clip mode is on" else "Memories is recording your screen")
            .setContentText(if (clip) "Tap Clip to keep the last few seconds. Nothing else is saved." else "Pull down the notification shade any time to stop and save.")
            .setContentIntent(openRecordTab())
        if (clip) b.addAction(action("Save last ${CaptureConfig.load(this).bufferSec} s", ACTION_SNAP, 13)).addAction(action("Start clip", ACTION_CLIP, 11)).addAction(action("Turn off", ACTION_STOP, 12)) else b.addAction(action("Stop and save", ACTION_STOP, 12))
        runCatching { getSystemService(NotificationManager::class.java).notify(ALERT_ID, b.build()) }
    }

    private fun refreshNotice() {
        runCatching { getSystemService(NotificationManager::class.java).notify(NOTE_ID, notice()) }
        tellLauncher()
    }

    /** Lets the Wonderdesk Launcher's floating button know what the recorder is doing, so it can hide itself from the recording and offer Clip and Stop. */
    private fun tellLauncher() = RecorderControl.tell(this)

    /** In a group of its own: bundled with the short pop-up, its Stop button was folded away just when a recording had begun. */
    private fun notice(): Notification {
        val b = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_tile_record).setGroup("rec-live").setOngoing(true).setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE).setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(openRecordTab())
        val c = CaptureConfig.load(this)
        if (c.clipMode && !RecorderState.writing) {
            b.setContentTitle("Clip mode is on").setContentText("Keeping the last ${c.bufferSec} seconds. Save them now, or start a clip that begins with them and runs until you stop.")
            b.addAction(action("Save last ${c.bufferSec} s", ACTION_SNAP, 4)); b.addAction(action("Start clip", ACTION_CLIP, 1)); b.addAction(action("Turn off", ACTION_STOP, 2))
        } else if (c.clipMode) {
            b.setContentTitle("Recording a clip").setContentText("Started ${c.bufferSec} seconds back. Stop to save it.").setUsesChronometer(true)
            b.addAction(action("Stop and save", ACTION_END_CLIP, 3)); b.addAction(action("Turn off", ACTION_STOP, 2))
        } else {
            b.setContentTitle("Recording the screen").setUsesChronometer(true).setWhen(RecorderState.startedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
            b.addAction(action("Stop and save", ACTION_STOP, 2))
        }
        return b.build()
    }

    private var screenWatch: android.content.BroadcastReceiver? = null
    private val turnWatch = object : DisplayManager.DisplayListener {
        override fun onDisplayChanged(id: Int) { if (id == android.view.Display.DEFAULT_DISPLAY) { main.removeCallbacks(turn); main.postDelayed(turn, 250) } }
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
    }
    /** A moment later, when the turn has settled, and not on the main thread: starting an encoder takes a while. */
    private val turn = Runnable { capture?.let { c -> Thread { runCatching { c.turned() } }.start() } }

    override fun onDestroy() {
        screenWatch?.let { runCatching { unregisterReceiver(it) } }; screenWatch = null
        main.removeCallbacks(turn); runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(turnWatch) }
        capture?.let { c -> Thread { runCatching { c.stop() } }.start() }
        capture = null
        if (live === this) live = null
        RecorderState.running = false; RecorderState.writing = false; tellLauncher()
        super.onDestroy()
    }

    companion object {
        const val ACTION_START = "dev.wonderdesk.memories.REC_START"
        const val ACTION_STOP = "dev.wonderdesk.memories.REC_STOP"
        const val ACTION_CLIP = "dev.wonderdesk.memories.REC_CLIP"
        const val ACTION_END_CLIP = "dev.wonderdesk.memories.REC_END_CLIP"
        const val ACTION_SNAP = "dev.wonderdesk.memories.REC_SNAP"
        private const val CHANNEL = "recorder_live"
        private const val ALERT_CHANNEL = "recorder_alert"
        private const val NOTE_ID = 4711
        private const val ALERT_ID = 4712

        fun ensureChannels(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            // The old low-importance channel cannot be raised, so the live one has a new id.
            runCatching { nm.deleteNotificationChannel("recorder") }
            if (nm.getNotificationChannel(CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(CHANNEL, "Screen recording", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Shows while Memories is recording the screen, with buttons to stop or clip"
                setSound(null, null); enableVibration(false); setShowBadge(false); lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            })
            if (nm.getNotificationChannel(ALERT_CHANNEL) == null) nm.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Recording started", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "A short pop-up when a screen recording or clip mode starts"
                setSound(null, null); enableVibration(false); setShowBadge(false)
            })
        }

        /** True when Android would actually show the recording notification. */
        fun notificationsWork(c: Context): Boolean {
            if (!androidx.core.app.NotificationManagerCompat.from(c).areNotificationsEnabled()) return false
            ensureChannels(c)
            val nm = c.getSystemService(NotificationManager::class.java)
            return nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
        }

        /**
         * Called from the screen-permission result while Memories is on screen. A plain start, not startForegroundService:
         * that one closes the app if the main thread is too busy to show the notification within a few seconds.
         */
        fun start(c: Context, resultCode: Int, data: Intent) {
            runCatching { c.startService(Intent(c, RecorderService::class.java).setAction(ACTION_START).putExtra("code", resultCode).putExtra("data", data)) }
                .onFailure { RecorderState.message = "Android didn't let the recording start. Open Memories and try again." }
        }
        /** The service while it runs, and when it last saved something. */
        @Volatile var live: RecorderService? = null
        @Volatile var savedAt = 0L

        /** Presses one of the recorder's buttons. Straight to the running service: starting a service from the background can be refused. */
        fun send(c: Context, action: String) {
            val s = live
            if (s != null) s.main.post { s.act(action) }
            else { RecorderState.running = false; RecorderState.writing = false; RecorderControl.tell(c) }
        }
    }
}

/** The recorder's state broadcast and the commands other Wonderdesk apps may send it (same-signature apps only). */
object RecorderControl {
    const val STATE = "dev.wonderdesk.memories.REC_STATE"
    const val CLIP = "dev.wonderdesk.memories.CTL_CLIP"
    const val SAVE_CLIP = "dev.wonderdesk.memories.CTL_SAVE_CLIP"
    /** Save the last N seconds right away (clip mode keeps going). */
    const val SNAP = "dev.wonderdesk.memories.CTL_SNAP"
    const val STOP = "dev.wonderdesk.memories.CTL_STOP"
    /** Only asks what is going on. The answer is always sent, also when nothing is. */
    const val ASK = "dev.wonderdesk.memories.CTL_ASK"

    /** Tells the Launcher's floating button exactly what the recorder is doing now. */
    fun tell(c: Context) {
        val cfg = CaptureConfig.load(c)
        runCatching { dev.wonderdesk.shared.WonderAssist.clear(c, "memories", "rec") }   // from versions that showed a card
        runCatching {
            c.sendBroadcast(Intent(STATE).setPackage("dev.wonderdesk.launcher").putExtra("running", RecorderState.running).putExtra("clip", if (RecorderState.running) RecorderState.clipMode else cfg.clipMode)
                .putExtra("writing", RecorderState.running && RecorderState.writing).putExtra("saving", RecorderState.savingNow).putExtra("since", RecorderState.startedAt)
                .putExtra("seconds", cfg.bufferSec).putExtra("savedAt", RecorderService.savedAt))
        }
    }
}

class RecorderControlReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        // Not recording (or Android closed Memories in the middle of it): the Launcher may still think so. Tell it what is true.
        if (!RecorderState.running || RecorderService.live == null) { RecorderState.running = false; RecorderState.writing = false; RecorderControl.tell(c); return }
        when (i.action) {
            RecorderControl.ASK -> RecorderControl.tell(c)
            RecorderControl.CLIP -> RecorderService.send(c, RecorderService.ACTION_CLIP)
            RecorderControl.SAVE_CLIP -> RecorderService.send(c, RecorderService.ACTION_END_CLIP)
            RecorderControl.SNAP -> RecorderService.send(c, RecorderService.ACTION_SNAP)
            RecorderControl.STOP -> RecorderService.send(c, RecorderService.ACTION_STOP)
        }
    }
}
