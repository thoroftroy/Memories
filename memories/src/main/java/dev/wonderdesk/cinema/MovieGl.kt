@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.wonderdesk.cinema

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.os.Handler
import android.os.Looper
import android.view.Surface
import androidx.media3.common.util.Size
import androidx.media3.effect.BaseGlShaderProgram
import androidx.media3.effect.GlEffect
import androidx.media3.effect.GlShaderProgram
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.max
import kotlin.math.min

/** One frame of the movie: everything the shader needs besides the video's picture. */
class Shot(val movie: Movie, val clip: Clip, val srcW: Int, val srcH: Int, val w: Int, val h: Int, val time: Long, val plain: Boolean = false, val hideWords: Boolean = false)

/**
 * Draws one frame of the movie. The preview and the export both use this, with the same shader, so what you see is what is saved. The only
 * difference is where the picture comes from: straight from the decoder in the preview ([oes]), or handed over by the export.
 */
class ShotPainter(private val oes: Boolean) {
    private var program = 0
    private var words = 0; private var wordsKey: Any? = null
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    private val at = HashMap<String, Int>()
    private fun u(n: String) = at.getOrPut(n) { GLES20.glGetUniformLocation(program, n) }

    private fun shader(kind: Int, src: String): Int {
        val s = GLES20.glCreateShader(kind); GLES20.glShaderSource(s, src); GLES20.glCompileShader(s)
        val ok = IntArray(1); GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
        check(ok[0] != 0) { "Shader: " + GLES20.glGetShaderInfoLog(s) }
        return s
    }
    fun create() {
        at.clear(); words = 0; wordsKey = null
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, VERTEX)); GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, (if (oes) "#extension GL_OES_EGL_image_external : require\n" else "") + FRAGMENT.replace("SAMPLER", if (oes) "samplerExternalOES" else "sampler2D")))
        GLES20.glLinkProgram(program); val ok = IntArray(1); GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { "Program: " + GLES20.glGetProgramInfoLog(program) }
    }

    /** [texture] is the video's picture, [turn] how to read it (the decoder's own matrix). */
    fun draw(texture: Int, turn: FloatArray, s: Shot) {
        val m = s.movie; val l = if (s.plain) Look() else m.look
        val shown = if (s.plain || s.hideWords) emptyList() else m.wordsAt(s.time)
        GLES20.glUseProgram(program)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE1); prepareWords(shown, s.w, s.h)
        GLES20.glUniform1i(u("uWords"), 1); GLES20.glUniform1f(u("uHasWords"), if (shown.isEmpty()) 0f else 1f)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        val target = if (oes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D
        GLES20.glBindTexture(target, texture)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR); GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE); GLES20.glTexParameteri(target, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glUniform1i(u("uPicture"), 0); GLES20.glUniformMatrix4fv(u("uTurn"), 1, false, turn, 0)
        GLES20.glUniformMatrix3fv(u("uGeo"), 1, false, Geometry.matrix(s.w.toFloat(), s.h.toFloat(), s.srcW.toFloat(), s.srcH.toFloat(), s.clip, m.framing), 0)
        GLES20.glUniform2f(u("uTexel"), 1f / s.srcW.coerceAtLeast(1), 1f / s.srcH.coerceAtLeast(1))
        GLES20.glUniform4f(u("uLight"), l.brightness, l.exposure, l.contrast, l.saturation); GLES20.glUniform4f(u("uTone"), l.highlights, l.shadows, l.warmth, l.tint)
        GLES20.glUniform4f(u("uFinish"), l.sharpness, l.vignette, l.fade, if (s.plain) 1f else m.fadeAt(s.time))
        val f = Filter.all.getOrElse(l.filter) { Filter.all[0] }.m
        GLES20.glUniformMatrix3fv(u("uFilter"), 1, false, floatArrayOf(f[0], f[4], f[8], f[1], f[5], f[9], f[2], f[6], f[10]), 0); GLES20.glUniform3f(u("uFilterAdd"), f[3], f[7], f[11])
        GLES20.glUniform1f(u("uFilterMix"), if (l.filter == 0) 0f else l.strength)
        val a = GLES20.glGetAttribLocation(program, "aAt"); GLES20.glEnableVertexAttribArray(a); GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0); GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDisable(GLES20.GL_BLEND); GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4); GLES20.glDisableVertexAttribArray(a)
    }

    private fun prepareWords(list: List<Words>, w: Int, h: Int) {
        if (list.isEmpty()) return
        if (words == 0) { val t = IntArray(1); GLES20.glGenTextures(1, t, 0); words = t[0] }
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, words)
        val key = Triple(list.map { it.copy(start = 0, end = 0) }, w, h); if (key == wordsKey) return
        wordsKey = key
        val k = min(1f, 1920f / max(w, h)); val b = WordsPaint.bitmap(list, (w * k).toInt().coerceAtLeast(2), (h * k).toInt().coerceAtLeast(2))
        for ((p, v) in listOf(GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE)) GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, p, v)
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, b, 0); b.recycle()
    }
    fun release() { if (program != 0) GLES20.glDeleteProgram(program); if (words != 0) GLES20.glDeleteTextures(1, intArrayOf(words), 0); program = 0; words = 0 }

    private companion object {
        const val VERTEX = "attribute vec2 aAt; varying highp vec2 vAt; void main() { vAt = aAt * .5 + .5; gl_Position = vec4(aAt, 0., 1.); }"
        const val FRAGMENT = """
precision highp float;
varying highp vec2 vAt;
uniform SAMPLER uPicture; uniform sampler2D uWords;
uniform mat4 uTurn; uniform mat3 uGeo; uniform vec2 uTexel;
uniform vec4 uLight; uniform vec4 uTone; uniform vec4 uFinish;
uniform mat3 uFilter; uniform vec3 uFilterAdd; uniform float uFilterMix; uniform float uHasWords;
const vec3 LUMA = vec3(.2126, .7152, .0722);
vec3 look(vec2 p) { return texture2D(uPicture, (uTurn * vec4(p, 0., 1.)).xy).rgb; }
void main() {
    vec2 p = (uGeo * vec3(vAt, 1.)).xy;
    vec3 c = vec3(0.);
    if (p.x >= -.0005 && p.x <= 1.0005 && p.y >= -.0005 && p.y <= 1.0005) {
        p = clamp(p, vec2(0.), vec2(1.));
        c = look(p);
        if (uFinish.x > .001) {
            vec2 dx = vec2(uTexel.x, 0.); vec2 dy = vec2(0., uTexel.y);
            vec3 around = (look(clamp(p + dx, 0., 1.)) + look(clamp(p - dx, 0., 1.)) + look(clamp(p + dy, 0., 1.)) + look(clamp(p - dy, 0., 1.))) * .25;
            c += (c - around) * uFinish.x * 2.2;
        }
        c = max(c, 0.) * exp2(uLight.y * .8);
        c = pow(clamp(c, 0., 1.), vec3(exp2(-uLight.x * .95)));
        float l = dot(c, LUMA);
        c *= 1. + uTone.y * (uTone.y > 0. ? .95 : .7) * (1. - smoothstep(.0, .55, l));
        float hi = smoothstep(.4, 1., l);
        c = uTone.x > 0. ? c + (1. - c) * hi * uTone.x * .6 : c * (1. + uTone.x * hi * .42);
        c = (c - .5) * (uLight.z > 0. ? 1. + uLight.z * .9 : 1. + uLight.z * .65) + .5;
        c *= vec3(1. + .16 * uTone.z + .06 * uTone.w, 1. + .02 * uTone.z - .1 * uTone.w, 1. - .16 * uTone.z + .06 * uTone.w);
        c = mix(vec3(dot(c, LUMA)), c, 1. + uLight.w);
        c = mix(c, uFilter * clamp(c, 0., 1.) + uFilterAdd, uFilterMix);
        c = mix(c, c * .72 + .13, uFinish.z);
        c = clamp(c, 0., 1.);
        c *= 1. - uFinish.y * .85 * smoothstep(.32, .78, length(vAt - .5));
    }
    if (uHasWords > .5) { vec4 t = texture2D(uWords, vec2(vAt.x, 1. - vAt.y)); c = t.rgb + c * (1. - t.a); }
    gl_FragColor = vec4(c * uFinish.w, 1.);
}
"""
    }
}

/** Letters on a clear picture of the movie's size. */
object WordsPaint {
    private fun paint(w: Words, h: Int) = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { textSize = w.size * h; typeface = Typeface.create("sans-serif-medium", if (w.style == 2) Typeface.BOLD else Typeface.NORMAL); textAlign = Paint.Align.CENTER; color = w.color }
    private fun lines(w: Words, p: Paint, width: Int): List<String> = w.text.trim().split('\n').flatMap { line ->
        val out = ArrayList<String>(); var now = ""
        for (word in line.split(' ')) { val next = if (now.isEmpty()) word else "$now $word"; if (now.isNotEmpty() && p.measureText(next) > width * .92f) { out += now; now = word } else now = next }
        out + now
    }
    /** Where the words are, in pixels: for touching and for the frame around the chosen ones. */
    fun box(w: Words, width: Int, height: Int): RectF {
        val p = paint(w, height); val l = lines(w, p, width); val tw = l.maxOf { p.measureText(it) }; val lh = p.fontSpacing; val pad = p.textSize * .35f
        return RectF(w.x * width - tw / 2 - pad, w.y * height - lh * l.size / 2 - pad * .5f, w.x * width + tw / 2 + pad, w.y * height + lh * l.size / 2 + pad * .5f)
    }
    fun bitmap(list: List<Words>, w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b ->
        val c = Canvas(b)
        for (t in list) {
            val p = paint(t, h); val l = lines(t, p, w); val r = box(t, w, h); val dark = luma(t.color) < .45f
            if (t.style == 2) c.drawRoundRect(r, p.textSize * .3f, p.textSize * .3f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (dark) 0xE6FFFFFF.toInt() else 0xB3000000.toInt() })
            val fm = p.fontMetrics; var y = t.y * h - p.fontSpacing * l.size / 2 - fm.ascent + (p.fontSpacing - (fm.descent - fm.ascent)) / 2
            for (line in l) {
                if (t.style == 1) c.drawText(line, t.x * w, y, Paint(p).apply { style = Paint.Style.STROKE; strokeWidth = p.textSize * .13f; strokeJoin = Paint.Join.ROUND; color = if (dark) 0xE6FFFFFF.toInt() else 0xD9000000.toInt() })
                if (t.style == 0) p.setShadowLayer(p.textSize * .1f, 0f, p.textSize * .04f, 0x99000000.toInt())
                c.drawText(line, t.x * w, y, p); y += p.fontSpacing
            }
        }
    }
    private fun luma(c: Int) = (.2126f * (c shr 16 and 255) + .7152f * (c shr 8 and 255) + .0722f * (c and 255)) / 255f
}

/**
 * The movie as an export effect, for one clip. It also makes the clip faster or slower by giving its pictures new times: the library's own
 * effect for that stops an export for good when a clip after the first one is sped up. More than 60 pictures a second are left out.
 */
class MovieEffect(private val movie: Movie, private val index: Int, private val srcW: Int, private val srcH: Int, private val w: Int, private val h: Int) : GlEffect {
    private val speed = movie.clips[index].speed
    override fun getDurationAfterEffectApplied(durationUs: Long): Long = if (speed == 1f) durationUs else (durationUs / speed).toLong()
    override fun toGlShaderProgram(context: Context, useHdr: Boolean): GlShaderProgram = object : BaseGlShaderProgram(useHdr, 1) {
        private val painter = ShotPainter(oes = false).apply { create() }
        private val turn = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
        private val startMs = movie.startOf(index)
        private var first = Long.MIN_VALUE; private var last = Long.MIN_VALUE
        override fun queueInputFrame(gl: androidx.media3.common.GlObjectsProvider, picture: androidx.media3.common.GlTextureInfo, presentationTimeUs: Long) {
            // Times may count from the start of the clip or of the movie: the first picture says which.
            if (first == Long.MIN_VALUE) first = presentationTimeUs
            val at = if (speed == 1f) presentationTimeUs else first + ((presentationTimeUs - first) / speed).toLong()
            if (speed > 1f && last != Long.MIN_VALUE && at - last < 16_000) { inputListener.onInputFrameProcessed(picture); inputListener.onReadyToAcceptInputFrame(); return }
            last = at; super.queueInputFrame(gl, picture, at)
        }
        override fun configure(inputWidth: Int, inputHeight: Int) = Size(w, h)
        override fun drawFrame(inputTexId: Int, presentationTimeUs: Long) {
            painter.draw(inputTexId, turn, Shot(movie, movie.clips[index], srcW, srcH, w, h, startMs + (presentationTimeUs - first) / 1000))
        }
        override fun release() { super.release(); painter.release() }
    }
}

/** The editor's picture. It redraws the frame it has whenever something changes, so a slider shows at once, playing or not. */
class MovieView(context: Context) : GLSurfaceView(context), GLSurfaceView.Renderer {
    /** Called on the main thread with the surface the player must draw on; null when it is gone. */
    var onSurface: ((Surface?) -> Unit)? = null
    /** What to draw. Reading it must be cheap: it is asked for every frame. */
    @Volatile var shot: (() -> Shot?)? = null
    private val main = Handler(Looper.getMainLooper())
    private val painter = ShotPainter(oes = true)
    private var picture: SurfaceTexture? = null; private var surface: Surface? = null; private var tex = 0
    private val turn = FloatArray(16)
    /** Frames that arrived and were not taken yet: each is taken in turn, or the picture would lag behind. */
    private val fresh = java.util.concurrent.atomic.AtomicInteger()
    private var have = false
    private var vw = 1; private var vh = 1
    @Volatile private var grab: Triple<Int, Int, (Bitmap?) -> Unit>? = null

    init { setEGLContextClientVersion(2); setEGLConfigChooser(8, 8, 8, 8, 0, 0); preserveEGLContextOnPause = true; setRenderer(this); renderMode = RENDERMODE_WHEN_DIRTY }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        painter.create(); have = false
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); tex = t[0]; GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        val old = surface; val oldPicture = picture
        val st = SurfaceTexture(tex); st.setOnFrameAvailableListener({ fresh.incrementAndGet(); requestRender() }, main); picture = st
        val s = Surface(st); surface = s
        main.post { onSurface?.invoke(s); old?.release(); oldPicture?.release() }
    }
    override fun onSurfaceChanged(gl: GL10?, w: Int, h: Int) { vw = w; vh = h }
    override fun onDrawFrame(gl: GL10?) {
        val n = fresh.getAndSet(0)
        if (n > 0) runCatching { repeat(n) { picture?.updateTexImage() }; picture?.getTransformMatrix(turn); have = true }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0); GLES20.glViewport(0, 0, vw, vh); GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        val s = shot?.invoke()
        if (have && s != null) runCatching { painter.draw(tex, turn, s) }
        grab?.let { (w, h, done) -> grab = null; val b = if (have && s != null) runCatching { read(s, w, h) }.getOrNull() else null; main.post { done(b) } }
    }
    /** The frame on screen at the movie's full size, as a picture. */
    fun grab(w: Int, h: Int, done: (Bitmap?) -> Unit) { grab = Triple(w, h, done); requestRender() }
    private fun read(s: Shot, w: Int, h: Int): Bitmap {
        val t = IntArray(1); val f = IntArray(1); GLES20.glGenTextures(1, t, 0); GLES20.glGenFramebuffers(1, f, 0)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]); GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, w, h, 0, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, f[0]); GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, t[0], 0); GLES20.glViewport(0, 0, w, h)
        painter.draw(tex, turn, Shot(s.movie, s.clip, s.srcW, s.srcH, w, h, s.time, s.plain, s.hideWords))
        val buf = ByteBuffer.allocateDirect(w * h * 4).order(ByteOrder.nativeOrder()); GLES20.glReadPixels(0, 0, w, h, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, buf)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0); GLES20.glDeleteFramebuffers(1, f, 0); GLES20.glDeleteTextures(1, t, 0)
        val raw = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888); buf.rewind(); raw.copyPixelsFromBuffer(buf)
        return Bitmap.createBitmap(raw, 0, 0, w, h, android.graphics.Matrix().apply { postScale(1f, -1f) }, false).also { if (it !== raw) raw.recycle() }
    }
    fun free() { val s = surface; val p = picture; surface = null; picture = null; onSurface?.invoke(null); s?.release(); p?.release() }
}
