package dev.wonderdesk.cinema

import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/**
 * Stands between the screen and the video encoder. Android draws the screen into [input], a square of [side] pixels, once and for the
 * whole recording: upright or sideways, the screen fits in its middle. From there the part with the screen in it goes to whichever encoder
 * is in use.
 *
 * The plain way, giving Android a new surface of the new size when the phone is turned, is not safe: Android either leaves the picture
 * where it was before the turn or, in the wrong moment, crashes as a whole and restarts the phone (seen on Android 15, in
 * ContentRecorder). So nothing Android captures into ever changes.
 */
class ScreenMixer(private val side: Int) {
    private val thread = HandlerThread("cinema-mixer").also { it.start() }
    private val handler = Handler(thread.looper)
    lateinit var input: Surface; private set
    private lateinit var texture: SurfaceTexture
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY; private var context: EGLContext = EGL14.EGL_NO_CONTEXT; private var config: EGLConfig? = null
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE; private var out: EGLSurface = EGL14.EGL_NO_SURFACE
    private var outW = 0; private var outH = 0
    private var program = 0; private var name = 0; private var got = false; private var last = 0L
    private val turn = FloatArray(16)
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)); position(0) }
    /** The screen's share of the square, 0 to 1 each way. */
    private var partW = 1f; private var partH = 1f
    @Volatile private var closed = false
    /** With the screen off there is nothing to draw, and a paused encoder doesn't take pictures. */
    @Volatile var paused = false

    /** Runs [f] on the drawing thread and waits for it, but never for ever: an encoder that hangs must not take the recorder with it. */
    private fun sync(f: () -> Unit) {
        val done = CountDownLatch(1); var bad: Throwable? = null
        if (!handler.post { try { f() } catch (e: Throwable) { bad = e } finally { done.countDown() } }) return
        check(done.await(3, TimeUnit.SECONDS)) { "The picture didn't arrive" }
        bad?.let { throw IllegalStateException(it.message, it) }
    }

    init { try { sync { setUp() } } catch (e: Throwable) { thread.quitSafely(); throw e } }

    private fun setUp() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY); val v = IntArray(2); check(EGL14.eglInitialize(display, v, 0, v, 1)) { "No graphics" }
        val configs = arrayOfNulls<EGLConfig>(1); val n = IntArray(1)
        EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE), 0, configs, 0, 1, n, 0)
        config = checkNotNull(configs[0]) { "No graphics for recording" }
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
        idle = EGL14.eglCreatePbufferSurface(display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(display, idle, idle, context)) { "No graphics" }
        fun shader(kind: Int, src: String) = GLES20.glCreateShader(kind).also { GLES20.glShaderSource(it, src); GLES20.glCompileShader(it) }
        program = GLES20.glCreateProgram()
        GLES20.glAttachShader(program, shader(GLES20.GL_VERTEX_SHADER, "attribute vec2 p; uniform vec2 part; uniform mat4 turn; varying vec2 uv; void main(){ gl_Position = vec4(p, 0., 1.); uv = (turn * vec4(p * part * .5 + .5, 0., 1.)).xy; }"))
        GLES20.glAttachShader(program, shader(GLES20.GL_FRAGMENT_SHADER, "#extension GL_OES_EGL_image_external : require\nprecision highp float; varying vec2 uv; uniform samplerExternalOES t; void main(){ gl_FragColor = vec4(texture2D(t, uv).rgb, 1.); }"))
        GLES20.glLinkProgram(program); val ok = IntArray(1); GLES20.glGetProgramiv(program, GLES20.GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { "Program: " + GLES20.glGetProgramInfoLog(program) }
        val t = IntArray(1); GLES20.glGenTextures(1, t, 0); name = t[0]; GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, name)
        for (k in listOf(GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_TEXTURE_MAG_FILTER)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES20.GL_LINEAR)
        for (k in listOf(GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_TEXTURE_WRAP_T)) GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, GLES20.GL_CLAMP_TO_EDGE)
        texture = SurfaceTexture(name).apply { setDefaultBufferSize(side, side); setOnFrameAvailableListener({ frame() }, handler) }
        input = Surface(texture)
    }

    private fun frame() {
        if (closed) return
        runCatching { texture.updateTexImage(); texture.getTransformMatrix(turn); got = true; draw(texture.timestamp) }
    }

    private fun draw(time: Long) {
        if (!got || paused || out == EGL14.EGL_NO_SURFACE || !EGL14.eglMakeCurrent(display, out, out, context)) return
        GLES20.glViewport(0, 0, outW, outH); GLES20.glClearColor(0f, 0f, 0f, 1f); GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        // As large as it fits: all of the video when it has the screen's shape, else with bars.
        val k = min(outW / partW, outH / partH); val w = Math.round(partW * k); val h = Math.round(partH * k)
        GLES20.glViewport((outW - w) / 2, (outH - h) / 2, w, h)
        GLES20.glUseProgram(program); GLES20.glActiveTexture(GLES20.GL_TEXTURE0); GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, name)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(program, "part"), partW, partH); GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(program, "turn"), 1, false, turn, 0)
        val p = GLES20.glGetAttribLocation(program, "p"); GLES20.glEnableVertexAttribArray(p); GLES20.glVertexAttribPointer(p, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        // Encoders want time to go forward.
        last = max(time, last + 1000); EGLExt.eglPresentationTimeANDROID(display, out, last); EGL14.eglSwapBuffers(display, out)
    }

    /** The screen is [w] by [h] now. */
    fun screen(w: Int, h: Int) = sync { val m = max(w, h).toFloat(); val a = w / m; val b = h / m; if (a != partW || b != partH) { partW = a; partH = b; draw(System.nanoTime()) } }

    /** From here on the pictures go to [s]; null: nowhere. The last one is drawn again, so a still screen gives a video too. */
    fun to(s: Surface?, w: Int = 0, h: Int = 0) = sync {
        EGL14.eglMakeCurrent(display, idle, idle, context)
        if (out != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, out); out = EGL14.EGL_NO_SURFACE
        if (s != null) { out = EGL14.eglCreateWindowSurface(display, config, s, intArrayOf(EGL14.EGL_NONE), 0); check(out != EGL14.EGL_NO_SURFACE) { "The encoder took no picture" }; outW = w; outH = h; draw(System.nanoTime()) }
    }
    /** Draws the last picture again. */
    fun again() { handler.post { runCatching { draw(System.nanoTime()) } } }

    fun close() {
        if (closed) return; closed = true
        runCatching { sync {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (out != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, out); EGL14.eglDestroySurface(display, idle); EGL14.eglDestroyContext(display, context); EGL14.eglReleaseThread()
            input.release(); texture.release()
        } }
        thread.quitSafely()
    }
}
