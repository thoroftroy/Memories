package dev.wonderdesk.cinema

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/*
 * What the video editor edits. Plain values without Android in them: every change makes a new [Movie], which is what undo keeps, what the
 * preview draws and what the export writes.
 */

/** A piece of one of the videos, [start] to [end] in that video's own time. */
data class Clip(val id: Int, val src: Int, val start: Long, val end: Long, val speed: Float = 1f, val volume: Float = 1f, val turn: Int = 0, val flip: Boolean = false) {
    /** How long it plays in the movie. */
    val len: Long get() = ((end - start) / speed).toLong()
}

/** The colours of the whole movie; everything 0 is the video as it was filmed. */
data class Look(
    val brightness: Float = 0f, val exposure: Float = 0f, val contrast: Float = 0f, val highlights: Float = 0f, val shadows: Float = 0f, val saturation: Float = 0f,
    val warmth: Float = 0f, val tint: Float = 0f, val sharpness: Float = 0f, val vignette: Float = 0f, val fade: Float = 0f,
    val filter: Int = 0, val strength: Float = 1f,
)

/** What part of the picture is seen, and in what shape. [aspect] is width by height, or null for the shape of the first video. */
data class Framing(val aspect: Float? = null, val fill: Boolean = true, val zoom: Float = 1f, val panX: Float = 0f, val panY: Float = 0f, val straighten: Float = 0f)

/** Words on the picture. [x] and [y] are where their middle is, 0 to 1 from the top left; [size] is the letters' height in picture heights. */
data class Words(val id: Int, val text: String, val start: Long, val end: Long, val x: Float = .5f, val y: Float = .82f, val size: Float = .06f, val color: Int = -1, val style: Int = 1)

/** Music or a voice under the movie, repeated until the movie ends. */
data class Song(val uri: String, val name: String, val len: Long, val volume: Float = .8f)

data class Movie(
    val clips: List<Clip> = emptyList(), val look: Look = Look(), val framing: Framing = Framing(), val words: List<Words> = emptyList(), val song: Song? = null,
    val mute: Boolean = false, val fadeIn: Boolean = false, val fadeOut: Boolean = false,
) {
    val total: Long get() = clips.sumOf { it.len }
    fun startOf(i: Int): Long { var t = 0L; for (k in 0 until min(i, clips.size)) t += clips[k].len; return t }
    /** The clip that plays at [t]; the last one at the very end. */
    fun indexAt(t: Long): Int { var a = 0L; for ((i, c) in clips.withIndex()) { a += c.len; if (t < a) return i }; return clips.lastIndex }
    /** Where [t] is in the time of clip [i]'s own video. */
    fun sourceTime(i: Int, t: Long): Long { val c = clips[i]; return (c.start + ((t - startOf(i)) * c.speed).toLong()).coerceIn(c.start, c.end) }
    private fun newId() = (clips.maxOfOrNull { it.id } ?: 0) + 1

    /** Cuts the clip at [t] in two, or null when that would leave a sliver. */
    fun split(t: Long): Movie? {
        val i = indexAt(t); val c = clips.getOrNull(i) ?: return null; val at = sourceTime(i, t)
        if (at - c.start < MIN_CLIP || c.end - at < MIN_CLIP) return null
        return copy(clips = clips.toMutableList().apply { set(i, c.copy(end = at)); add(i + 1, c.copy(id = newId(), start = at)) })
    }
    /** Moves the ends of a clip, never past its video ([dur]) or each other. */
    fun trim(i: Int, start: Long, end: Long, dur: Long): Movie {
        val c = clips[i]; val s = if (start != c.start) start.coerceIn(0, max(0, c.end - MIN_CLIP)) else c.start; val e = if (end != c.end) end.coerceIn(min(dur, s + MIN_CLIP), dur) else c.end
        return copy(clips = clips.toMutableList().apply { set(i, c.copy(start = s, end = e)) })
    }
    fun with(i: Int, f: (Clip) -> Clip) = copy(clips = clips.toMutableList().apply { set(i, f(this[i])) })
    fun remove(i: Int) = copy(clips = clips.filterIndexed { k, _ -> k != i })
    fun twice(i: Int) = copy(clips = clips.toMutableList().apply { add(i + 1, this[i].copy(id = newId())) })
    fun move(i: Int, to: Int) = copy(clips = clips.toMutableList().apply { add(to.coerceIn(0, size - 1), removeAt(i)) })
    fun add(src: Int, dur: Long, at: Int = clips.size) = copy(clips = clips.toMutableList().apply { add(at, Clip(newId(), src, 0, dur)) })
    /** The words that show at [t]. */
    fun wordsAt(t: Long) = words.filter { t >= it.start && t < it.end && it.text.isNotBlank() }
    /** 0 is black, 1 the full picture (and sound): the fades at the ends. */
    fun fadeAt(t: Long): Float {
        val span = min(FADE, max(1, total / 2)).toFloat(); var f = 1f
        if (fadeIn) f = min(f, t / span); if (fadeOut) f = min(f, (total - t) / span)
        return f.coerceIn(0f, 1f)
    }

    /** The movie's size in pixels: the first video's shape or the chosen one, [short] pixels on its short side (0: as filmed). Always even. */
    fun size(firstW: Int, firstH: Int, short: Int): Pair<Int, Int> {
        val c = clips.firstOrNull(); val w = if ((c?.turn ?: 0) % 180 != 0) firstH else firstW; val h = if ((c?.turn ?: 0) % 180 != 0) firstW else firstH
        if (w <= 0 || h <= 0) return 1280 to 720
        val a = framing.aspect ?: (w.toFloat() / h); val s = if (short > 0) short else min(w, h)
        fun even(v: Float) = (v / 2f + .5f).toInt().coerceAtLeast(1) * 2
        return if (a >= 1f) even(s * a) to even(s.toFloat()) else even(s.toFloat()) to even(s / a)
    }

    companion object { const val MIN_CLIP = 200L; const val FADE = 800L }
}

/**
 * Undo and redo over whole movies. A slider or a drag makes many changes that are one step: they carry the same [step] name and only the
 * first is remembered, until [settle].
 */
class Steps<T>(private val most: Int = 60) {
    private val back = ArrayDeque<T>(); private val forth = ArrayDeque<T>(); private var last: String? = null
    val canUndo get() = back.isNotEmpty(); val canRedo get() = forth.isNotEmpty()
    fun changed(before: T, step: String?) { if (step == null || step != last) { back.addLast(before); if (back.size > most) back.removeFirst() }; forth.clear(); last = step }
    fun settle() { last = null }
    fun undo(now: T): T? { last = null; return back.removeLastOrNull()?.also { forth.addLast(now) } }
    fun redo(now: T): T? { last = null; return forth.removeLastOrNull()?.also { back.addLast(now) } }
}

/** A colour filter: three rows of red, green, blue and an amount to add. */
class Filter(val name: String, val m: FloatArray) {
    companion object {
        private fun sat(s: Float): FloatArray { val r = .2126f * (1 - s); val g = .7152f * (1 - s); val b = .0722f * (1 - s); return floatArrayOf(r + s, g, b, 0f, r, g + s, b, 0f, r, g, b + s, 0f) }
        private fun gain(r: Float, g: Float, b: Float, add: Float = 0f) = floatArrayOf(r, 0f, 0f, add, 0f, g, 0f, add, 0f, 0f, b, add)
        private fun lift(r: Float, g: Float, b: Float) = floatArrayOf(1f, 0f, 0f, r, 0f, 1f, 0f, g, 0f, 0f, 1f, b)
        private fun con(k: Float) = gain(k, k, k, .5f - .5f * k)
        /** First this one, then [o]. */
        private infix fun FloatArray.then(o: FloatArray): FloatArray { val a = this; return FloatArray(12) { i -> val r = i / 4; val c = i % 4; o[r * 4] * a[c] + o[r * 4 + 1] * a[4 + c] + o[r * 4 + 2] * a[8 + c] + if (c == 3) o[r * 4 + 3] else 0f } }
        val all = listOf(
            Filter("None", gain(1f, 1f, 1f)), Filter("Vivid", sat(1.38f) then con(1.12f)), Filter("Golden", sat(1.1f) then gain(1.12f, 1.02f, .84f, .01f)), Filter("Cool", sat(1.05f) then gain(.92f, 1f, 1.13f)),
            Filter("Cinema", con(1.1f) then sat(.92f) then floatArrayOf(1.08f, .03f, -.05f, 0f, 0f, 1f, .01f, .005f, -.04f, .06f, 1f, .035f)), Filter("Film", sat(.82f) then con(.88f) then lift(.05f, .035f, .02f)),
            Filter("Faded", sat(.72f) then con(.78f) then lift(.03f, .04f, .06f)), Filter("Rose", sat(1.02f) then gain(1.08f, .95f, 1.03f, .015f)), Filter("Forest", sat(.95f) then gain(.94f, 1.06f, .9f)),
            Filter("Mono", sat(0f)), Filter("Noir", sat(0f) then con(1.45f)), Filter("Sepia", sat(0f) then gain(1.1f, .93f, .72f, .01f)),
        )
    }
}

/** Where each point of the finished picture comes from. */
object Geometry {
    /**
     * A 3 by 3 matrix, column after column, from the finished picture (0 to 1, up is up) to the video's picture (the same). [cw] and [ch] are
     * the finished size, [sw] and [sh] the video's as it was filmed. Straightening zooms in just enough to leave no empty corners.
     */
    fun matrix(cw: Float, ch: Float, sw: Float, sh: Float, clip: Clip, f: Framing): FloatArray {
        val tw = if (clip.turn % 180 != 0) sh else sw; val th = if (clip.turn % 180 != 0) sw else sh
        val a = Math.toRadians(f.straighten.toDouble()).toFloat(); val c = cos(a); val s = sin(a)
        val scale = scale(cw, ch, tw, th, f)
        // Finished pixels from the middle, less the shift, turned back, in pixels of the turned video.
        val px = f.panX * cw; val py = f.panY * ch
        fun at(u: Float, v: Float): Pair<Float, Float> {
            val x = (u - .5f) * cw - px; val y = (v - .5f) * ch + py
            var rx = (c * x + s * y) / scale / tw; var ry = (-s * x + c * y) / scale / th
            if (clip.flip) rx = -rx
            // Undo the quarter turns (they are clockwise).
            repeat(((clip.turn / 90) % 4 + 4) % 4) { val t = rx; rx = -ry; ry = t }
            return rx + .5f to ry + .5f
        }
        val o = at(0f, 0f); val x = at(1f, 0f); val y = at(0f, 1f)
        return floatArrayOf(x.first - o.first, x.second - o.second, 0f, y.first - o.first, y.second - o.second, 0f, o.first, o.second, 1f)
    }
    private fun scale(cw: Float, ch: Float, tw: Float, th: Float, f: Framing): Float {
        val a = Math.toRadians(f.straighten.toDouble()); val c = abs(cos(a)).toFloat(); val s = abs(sin(a)).toFloat()
        return (if (f.fill) max((cw * c + ch * s) / tw, (cw * s + ch * c) / th) else min(cw / tw, ch / th)) * f.zoom.coerceIn(1f, 8f)
    }
    /** Keeps the picture over the whole frame: how far it can be moved at this zoom, in frames. */
    fun hold(f: Framing, cw: Float, ch: Float, sw: Float, sh: Float, turn: Int): Framing {
        val tw = if (turn % 180 != 0) sh else sw; val th = if (turn % 180 != 0) sw else sh; val k = scale(cw, ch, tw, th, f)
        val a = Math.toRadians(f.straighten.toDouble()); val c = abs(cos(a)).toFloat(); val s = abs(sin(a)).toFloat()
        // The room left on each side of the frame inside the turned picture; taking the smaller for both keeps corners covered at an angle.
        var rx = (tw * k - (cw * c + ch * s)) / 2f; var ry = (th * k - (cw * s + ch * c)) / 2f
        if (abs(f.straighten) > .05f) { val m = min(rx, ry) / (c + s); rx = m; ry = m }
        rx = max(0f, rx) / cw; ry = max(0f, ry) / ch
        return f.copy(panX = f.panX.coerceIn(-rx, rx), panY = f.panY.coerceIn(-ry, ry))
    }
}
