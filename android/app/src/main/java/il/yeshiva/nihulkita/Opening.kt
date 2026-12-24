package il.yeshiva.nihulkita

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * The opening: the folded check spins in, stops, the floor lights up and the light opens into the app.
 * The same picture as the site's own opening (foldEngine in index.html). Here it is drawn straight by the graphics chip,
 * on a surface, a thread and a GL context of its own, so it starts with the app and loading the page cannot make it stutter.
 * It rests on the standing check until the page is ready (see go), and only then the light opens.
 */
@SuppressLint("ViewConstructor")
class Opening(context: Context, private val onStart: () -> Unit, private val onOpen: () -> Unit, private val onEnd: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback, Choreographer.FrameCallback {

    private val thread = HandlerThread("opening", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val hand = Handler(thread.looper)
    private lateinit var clock: Choreographer
    private val lock = Any()
    private var alive = false           // the surface can be drawn on
    @Volatile private var ready = false // the page is loaded and drawn
    @Volatile private var seen = false  // the phone uncovered the app
    private var began = false
    private var time = 0f
    private var held = 0f               // how long it rested, waiting for the page
    private var last = 0L
    private var frames = 0
    private var resting = false
    private var redraw = false
    private var opened = false
    private var ended = false
    private val gaps = ArrayList<Int>()
    private var gl: Gl? = null

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
        isClickable = true
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        hand.post { clock = Choreographer.getInstance() }
    }

    /** The app is on the screen: from now on the check may spin. Before that it would spin behind the phone's own blue screen, unseen. */
    fun begin() { seen = true }

    /** The page is ready behind: the light may open. */
    fun go() { ready = true }

    override fun surfaceCreated(h: SurfaceHolder) {}
    override fun surfaceChanged(h: SurfaceHolder, format: Int, w: Int, hgt: Int) {
        synchronized(lock) { alive = true }
        hand.post {
            synchronized(lock) {
                if (!alive || ended) return@synchronized
                try {
                    val from = System.nanoTime()
                    val g = gl ?: Gl().also { gl = it }
                    g.attach(h, w, hgt)
                    if (!began) { g.draw(0f); g.draw(.6f); g.draw(2.5f); glFinish(); g.draw(0f); g.show(); Log.i("KITA", "opening prepared in ${(System.nanoTime() - from) / 1_000_000}ms") }
                    tell("surface ${w}x$hgt")
                } catch (e: Exception) { broken(e); return@synchronized }
                redraw = true
                clock.removeFrameCallback(this)
                clock.postFrameCallback(this)
            }
        }
    }
    override fun surfaceDestroyed(h: SurfaceHolder) { synchronized(lock) { alive = false; gl?.detach() } }

    override fun doFrame(now: Long) {
        if (ended) return
        if (!seen) { clock.postFrameCallback(this); return }
        began = true
        val gap = if (last == 0L) 0f else (now - last) / 1e9f
        if (last != 0L && !resting) gaps.add((gap * 1000).roundToInt())
        last = now
        // when the phone stops for a moment the check waits with it: a part of the opening is never skipped
        time += min(gap, STEP)
        if (!ready && time > REST) { held += gap; time = REST }
        val t = time
        // standing still: nothing changes, so nothing is drawn, and all of the phone's power goes to loading the page
        if (t == REST && resting && !redraw) { clock.postFrameCallback(this); return }
        resting = t == REST; redraw = false
        if (gap > .024f && t < REST) gl?.lighter()
        val leave = clamp((t - FLOOD1) / FADE)
        val ok = synchronized(lock) {
            if (!alive) false else try { gl!!.run { if (t < FLOOD1) draw(t) else leave(leave); show() }; true }
            catch (e: Exception) { broken(e); return }
        }
        if (++frames == 3) post(onStart)
        if (t >= FLOOD1 && !opened) { opened = true; post(onOpen) }
        if (leave >= 1f) finish() else if (ok) clock.postFrameCallback(this)
    }

    private var failed = false
    /** The drawing failed: once more from the beginning on a new surface, and only then without an opening. */
    private fun broken(e: Exception) {
        Log.w("KITA", "opening", e); tell("$e")
        synchronized(lock) { try { gl?.release() } catch (x: Exception) { Log.w("KITA", "release", x) }; gl = null }
        if (failed) { finish(); return }
        failed = true
        post { visibility = GONE; post { if (!ended) visibility = VISIBLE } }
    }

    private fun finish() {
        if (ended) return
        ended = true
        if (frames < 3) post(onStart)
        if (!opened) { opened = true; post(onOpen) }
        tell("${gaps.size} frames, longest ${gaps.maxOrNull()}")
        Log.i("KITA", "opening: ${gaps.size} frames, longest ${gaps.maxOrNull()}ms, over 34ms: ${gaps.count { it > 34 }}, rested ${(held * 1000).roundToInt()}ms")
        synchronized(lock) { alive = false; gl?.release(); gl = null }
        post(onEnd); thread.quitSafely()
    }

    /** The app is closing in the middle, or there is an error to show. */
    fun stop() { hand.post { ended = true; synchronized(lock) { alive = false; gl?.release(); gl = null }; thread.quitSafely() } }

    /** Everything that is drawn, by the time since the start. Sizes are in pixels, y goes down. */
    private class Gl {
        private val display: EGLDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        private val config: EGLConfig
        private val context: EGLContext
        private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
        private var ground = 0; private var plane = 0; private var mark = 0; private var flood = 0; private var shade = 0
        private var sheet = 0; private var frame = 0; private var sw = 0; private var sh = 0   // where the moments of the spin are added up
        private var w = 0; private var h = 0
        private var s = 0f; private var u = 0f; private var cx = 0f; private var fy = 0f
        private var cap = 12
        private val places = HashMap<String, Int>()

        init {
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "display" }
            val c = arrayOfNulls<EGLConfig>(1)
            EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE), 0, c, 0, 1, v, 0)
            config = checkNotNull(c[0]) { "config" }
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "context" }
        }

        fun attach(holder: SurfaceHolder, width: Int, height: Int) {
            // a surface that is still in use stays taken, and the phone may only have changed its size: let go of it first
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            detach()
            surface = EGL14.eglCreateWindowSurface(display, config, holder.surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)) { "surface" }
            if (ground == 0) {
                ground = program(GROUND); plane = program(PLANE); mark = program(MARK); flood = program(FLOOD)
                val id = IntArray(1); glGenBuffers(1, id, 0); glBindBuffer(GL_ARRAY_BUFFER, id[0])
                val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).apply { position(0) }
                glBufferData(GL_ARRAY_BUFFER, 32, corners, GL_STATIC_DRAW)
                glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
                glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            }
            if (width != w || height != h) {
                w = width; h = height
                s = min(w * .30f / 320f, h * .17f / 312f); u = s * 320f; cx = w / 2f; fy = h * .5f + 156f * s
                makeShade(); makeSheet()
            }
            glViewport(0, 0, w, h)
        }

        /** Leaves the window; may be called from the main thread while nothing is drawn. */
        fun detach() {
            if (surface == EGL14.EGL_NO_SURFACE) return
            val s0 = surface; surface = EGL14.EGL_NO_SURFACE
            EGL14.eglDestroySurface(display, s0)
        }

        fun release() {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            detach(); EGL14.eglDestroyContext(display, context); EGL14.eglReleaseThread()
        }

        fun show() { check(EGL14.eglSwapBuffers(display, surface)) { "swap" } }

        /** A frame came late: fewer blur steps, never fewer frames. */
        fun lighter() { if (cap > 4) cap -= 2 }

        private fun program(fragment: String): Int {
            fun part(kind: Int, code: String) = glCreateShader(kind).also { x ->
                glShaderSource(x, code); glCompileShader(x)
                val ok = IntArray(1); glGetShaderiv(x, GL_COMPILE_STATUS, ok, 0); check(ok[0] != 0) { glGetShaderInfoLog(x) }
            }
            return glCreateProgram().also { p ->
                glAttachShader(p, part(GL_VERTEX_SHADER, VERTEX)); glAttachShader(p, part(GL_FRAGMENT_SHADER, HEAD + fragment)); glBindAttribLocation(p, 0, "c"); glLinkProgram(p)
                val ok = IntArray(1); glGetProgramiv(p, GL_LINK_STATUS, ok, 0); check(ok[0] != 0) { glGetProgramInfoLog(p) }
            }
        }

        private fun at(p: Int, name: String) = places.getOrPut("$p$name") { glGetUniformLocation(p, name) }

        /** Fills a rectangle (left, top, right, bottom, in pixels) with the program p. */
        private fun fill(p: Int, l: Float, t: Float, r: Float, b: Float) {
            glUniform4f(at(p, "uBox"), l / w * 2 - 1, 1 - t / h * 2, r / w * 2 - 1, 1 - b / h * 2)
            glUniform4f(at(p, "uSpot"), l, t, r, b)
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4)
        }

        /** The soft shadow of the standing check. */
        private fun makeShade() {
            val k = s * .5f
            val b = Bitmap.createBitmap((580 * k).toInt(), (570 * k).toInt(), Bitmap.Config.ARGB_8888)
            val c = Canvas(b); c.scale(k, k); c.translate(290f, 420f + 14f)
            val both = Path()
            for (a in ARMS) {
                val x = (a.len * cos(a.angle)).toFloat()
                both.moveTo(0f, 0f); both.lineTo(x, -a.rise); both.lineTo(x, -a.rise - HEIGHT); both.lineTo(0f, -HEIGHT); both.close()
            }
            c.drawPath(both, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(153, 6, 20, 82); maskFilter = BlurMaskFilter(22f, BlurMaskFilter.Blur.NORMAL) })
            if (shade == 0) shade = texture()
            glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D, shade); GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); b.recycle()
        }

        private fun texture(): Int {
            val id = IntArray(1); glGenTextures(1, id, 0); glBindTexture(GL_TEXTURE_2D, id[0])
            for (n in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, n, GL_CLAMP_TO_EDGE)
            for (n in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, n, GL_LINEAR)
            return id[0]
        }

        private fun makeSheet() {
            sw = (580 * s).roundToInt(); sh = (420 * s + 20 * s).roundToInt()
            glActiveTexture(GL_TEXTURE0)
            if (sheet == 0) { sheet = texture(); val id = IntArray(1); glGenFramebuffers(1, id, 0); frame = id[0] }
            glBindTexture(GL_TEXTURE_2D, sheet)
            glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, sw, sh, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
            glBindFramebuffer(GL_FRAMEBUFFER, frame)
            glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, sheet, 0)
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE) { "sheet" }
            glBindFramebuffer(GL_FRAMEBUFFER, 0)
        }

        fun draw(t: Float) {
            val into = clamp((t - IN) / .42f); val come = 1 - (1 - into).pow(3)
            val shown = smooth(into * 2.6f); val drop = -(1 - come) * h * .16f
            val stop = smooth((t - (IN + SPIN * .72f)) / .55f); val land = smooth((t - IN - .22f) / .3f)
            val f = clamp((t - FLOOD0) / (FLOOD1 - FLOOD0))
            if (shown > 0f) spinTo(t, f)
            glUseProgram(ground)
            val a = Math.toRadians(155.0); val half = (abs(w * sin(a)) + abs(h * cos(a))) / 2
            glUniform4f(at(ground, "uLine"), w / 2f, h / 2f, (sin(a) / (2 * half)).toFloat(), (-cos(a) / (2 * half)).toFloat())
            glUniform1f(at(ground, "uMelt"), smooth(t / .3f))     // the phone's own opening is flat blue: melt from it
            glUniform4f(at(ground, "uBack"), cx + 14 * s, fy - 150 * s + drop, u * 1.25f, shown * (.58f + .14f * stop))
            glUniform4f(at(ground, "uFloor"), cx, fy, u * (.62f + .35f * stop + .9f * smooth(f)), clamp(land * .2f + stop * .38f + smooth(f * 1.4f) * .4f))
            fill(ground, 0f, 0f, w.toFloat(), h.toFloat())
            if (shown > 0f) drawMark(t, .62f + .38f * come, drop, shown, stop, f)
            if (f > 0f) {
                val big = u * .25f + (hypot(w.toFloat(), h.toFloat()) * 1.3f - u * .25f) * f.pow(2.1f)
                glUseProgram(flood)
                glUniform4f(at(flood, "uFlood"), cx, fy, big, big * (.3f + .7f * smooth(f * 1.5f)))
                glUniform2f(at(flood, "uAlpha"), smooth(f * 1.7f), smooth((f - .36f) / .6f))
                fill(flood, 0f, 0f, w.toFloat(), h.toFloat())
            }
        }

        /** By now all is light: it melts and uncovers the app. */
        fun leave(p: Float) {
            val a = (1 - p).pow(2)
            glClearColor(238 / 255f * a, 241 / 255f * a, 252 / 255f * a, a); glClear(GL_COLOR_BUFFER_BIT)
        }

        private fun drawMark(t: Float, k: Float, drop: Float, shown: Float, stop: Float, f: Float) {
            glUseProgram(mark)
            glUniform4f(at(mark, "uLight"), shown, smooth((t - IN - .42f) / .3f) * (.13f + .12f * stop) * (1 - smooth(f * 1.5f)),
                smooth((t - 1.25f) / .35f) * .9f * (1 - .6f * smooth(f)), 0f)
            glUniform1i(at(mark, "uSheet"), 0); glUniform1i(at(mark, "uShade"), 1)
            glUniform3f(at(mark, "uAt"), cx, fy + drop, k * s)
            fill(mark, cx - 290 * s * k, fy + drop - 420 * s * k, cx + 290 * s * k, fy + drop + 150 * s * k)
        }

        /** The check of this frame, onto its own sheet. While it is fast, the eye sees several moments together. */
        private fun spinTo(t: Float, f: Float) {
            val p = clamp((t - IN) / SPIN)
            val persp = 1 - p.pow(6); val lit = 1 - p.pow(8)
            val speed = abs(spin(t + .004f) - spin(t - .004f)) / .008
            val n = (speed * .45).coerceIn(1.0, cap.toDouble()).roundToInt().let { if (it < 4) 1 else it }
            glBindFramebuffer(GL_FRAMEBUFFER, frame); glViewport(0, 0, sw, sh)
            glClearColor(0f, 0f, 0f, 0f); glClear(GL_COLOR_BUFFER_BIT)
            glBlendFunc(GL_ONE, GL_ONE)
            glUseProgram(plane)
            glUniform4f(at(plane, "uBox"), -1f, -1f, 1f, 1f); glUniform4f(at(plane, "uSpot"), -290f, -420f, 290f, 20f)
            glUniform4f(at(plane, "uPart"), 1f / n, 1 / s, smooth((t - 1.55f) / .6f) * .55f + smooth(f) * .45f, 0f)
            for (i in 0 until n) { pose(if (n == 1) t else t + (i / (n - 1f) - .5f) / 95f, persp, lit); glDrawArrays(GL_TRIANGLE_STRIP, 0, 4) }
            glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            glBindFramebuffer(GL_FRAMEBUFFER, 0); glViewport(0, 0, w, h)
        }

        private fun spin(t: Float): Double {
            val q = clamp((t - IN) / SPIN) - 1.0
            return -(1.36 * q * q * q + .36 * q * q) * TURNS * 2 * PI
        }

        /** One moment of the spin: its two planes, the far one first. */
        private fun pose(t: Float, persp: Float, lit: Float) {
            val phi = spin(t); val p = clamp((t - IN) / SPIN)
            val r = sin((t - IN) * 9.0) * .085 * (1.0 - p).pow(1.3)
            glUniform2f(at(plane, "uTurn"), cos(r).toFloat(), sin(r).toFloat())
            val first = if (sin(ARMS[0].angle + phi) <= sin(ARMS[1].angle + phi)) 0 else 1
            for (j in 0..1) {
                val a = ARMS[if (j == 0) first else 1 - first]; val v = if (j == 0) "A" else "B"
                val th = a.angle + phi; val ct = cos(th); val k = (1 + persp * a.len * sin(th) / 1100).toFloat()
                var x = (a.len * ct).toFloat() * k; if (abs(x) < .05f) x = .05f
                val front = ct * cos(a.angle) > 0
                val dl = ((abs(cos(th + .35)) - abs(cos(a.angle + .35))) * lit).toFloat()
                fun tone(name: String, own: IntArray, dark: IntArray, d: Float) {
                    fun one(c: Int): Float { val m = if (front) own[c].toFloat() else own[c] + (dark[c] - own[c]) * d; return clamp((if (dl < 0) m + (DARK[c] - m) * -dl * .75f else m + (LIGHT[c] - m) * dl * .8f) / 255f) }
                    glUniform3f(at(plane, name + v), one(0), one(1), one(2))
                }
                tone("uFrom", a.from, BACK0, .45f); tone("uTo", a.to, BACK1, .35f)
                val glint = clamp(cos(th * 2 + .5).toFloat()).pow(14) * lit * .55f
                glUniform4f(at(plane, "uGeo$v"), x, -a.rise * k, HEIGHT * k, glint)
                glUniform3f(at(plane, "uSide$v"), if (a.short) .75f else .24f, if (a.short) (if (front) -.5f else -.35f) else (if (front) .22f else .08f), if (a.short) .5f else .88f)
            }
        }
    }

    private class Arm(val len: Double, val angle: Double, val rise: Float, val from: IntArray, val to: IntArray, val short: Boolean)

    companion object {
        const val FLAT = 0xFF1F4ADF.toInt()   // the same as @color/blue
        private const val IN = .10f
        private const val SPIN = 1.35f
        private const val FLOOD0 = 1.85f
        private const val FLOOD1 = 2.45f
        private const val REST = 1.85f
        private const val FADE = .36f
        private const val STEP = .034f

        /** What happened in the last opening, for finding out why it did not show on some phone. */
        @Volatile var report = ""
        private fun tell(what: String) { report = (report + "; " + what).takeLast(600) }
        private const val TURNS = 5
        private const val FOLD = .46
        private const val HEIGHT = 114f
        private val DARK = intArrayOf(10, 28, 120)
        private val LIGHT = intArrayOf(235, 250, 255)
        private val BACK0 = intArrayOf(20, 54, 190)
        private val BACK1 = intArrayOf(30, 80, 225)
        // two planes hinged on a vertical fold; at rest they project exactly to the logo
        private val ARMS = arrayOf(
            Arm(118.0 / cos(FOLD), PI + FOLD, 114f, intArrayOf(108, 157, 255), intArrayOf(74, 127, 255), true),
            Arm(202.0 / cos(FOLD), -FOLD, 198f, intArrayOf(56, 168, 255), intArrayOf(156, 241, 255), false))
        private fun clamp(v: Float) = max(0f, min(1f, v))
        private fun smooth(v: Float): Float { val t = clamp(v); return t * t * (3 - 2 * t) }

        // every rectangle: where it is on the screen (uBox), and what place its corners have for the drawing (uSpot, y goes down)
        private const val VERTEX = """
attribute vec2 c;uniform vec4 uBox,uSpot;varying highp vec2 at;
void main(){at=mix(uSpot.xy,uSpot.zw,c);gl_Position=vec4(mix(uBox.xy,uBox.zw,c),0.,1.);}"""

        private const val HEAD = """
precision highp float;
varying highp vec2 at;
float sat(float v){return clamp(v,0.,1.);}
float grain(){return (fract(52.9829189*fract(dot(floor(gl_FragCoord.xy),vec2(.06711056,.00583715))))-.5)/255.;}
vec4 stop(float a,float r,float g,float b){return vec4(vec3(r,g,b)/255.*a,a);}
vec4 part(vec4 a,vec4 b,float x,float y,float r){return mix(a,b,sat((r-x)/(y-x)));}
"""
        private const val GROUND = """
uniform vec4 uLine,uBack,uFloor;uniform float uMelt;
void main(){
  vec2 p=at;
  vec3 c=mix(vec3(42.,92.,255.),vec3(18.,51.,184.),clamp(dot(p-uLine.xy,uLine.zw)+.5,0.,1.))/255.;
  c=mix(vec3(31.,74.,223.)/255.,c,uMelt);
  float r=length(p-uBack.xy)/uBack.z;
  if(r<1.&&uBack.w>0.){vec4 g=part(stop(1.,120.,176.,255.),stop(.5,92.,146.,255.),0.,.4,r);g=part(g,vec4(0.),.4,1.,r)*uBack.w;c=c*(1.-g.a)+g.rgb;}
  r=length((p-uFloor.xy)/vec2(uFloor.z,uFloor.z*.17));
  if(r<1.&&uFloor.w>0.){vec4 g=part(stop(1.,214.,242.,255.),stop(.6,140.,205.,255.),0.,.22,r);g=part(g,stop(.2,90.,150.,255.),.22,.6,r);g=part(g,vec4(0.),.6,1.,r)*uFloor.w;c=c*(1.-g.a)+g.rgb;}
  gl_FragColor=vec4(c+grain(),1.);
}"""
        private const val FLOOD = """
uniform vec4 uFlood;uniform vec2 uAlpha;
void main(){
  float r=length((at-uFlood.xy)/uFlood.zw);
  vec4 g=part(stop(.92,226.,238.,255.),stop(.66,205.,226.,255.),0.,.24,r);g=part(g,stop(.34,170.,206.,255.),.24,.55,r);
  g=part(g,stop(.1,150.,195.,255.),.55,.8,r);g=part(g,vec4(0.),.8,1.,r)*uAlpha.x;
  vec4 w=stop(uAlpha.y,238.,241.,252.);
  g=g*(1.-w.a)+w;gl_FragColor=vec4(g.rgb+grain()*g.a,g.a);
}"""
        private const val PLANE = """
uniform vec4 uPart,uGeoA,uGeoB;uniform vec3 uFromA,uFromB,uToA,uToB,uSideA,uSideB;uniform vec2 uTurn;
vec4 arm(vec2 q,vec4 g,vec3 c0,vec3 c1,vec3 s){
  float px=uPart.y,x=g.x,m=q.x*sign(x),u=q.x/x,y2=g.y-g.z;
  float up=(y2+114.)/x,lo=g.y/x,cu=inversesqrt(1.+up*up),d=(q.y+114.-up*q.x)*cu;
  float a=sat(m/px+.5)*sat((abs(x)-m)/px+.5)*sat(d/px+.5)*sat((lo*q.x-q.y)*inversesqrt(1.+lo*lo)/px+.5);
  vec2 v=vec2(x,g.y-g.z*.5);
  vec3 c=mix(c0,c1,sat(dot(q,v)/dot(v,v)));
  c=mix(c,s.y<0.?vec3(6.,20.,82.)/255.:vec3(1.),sat(1.-u/s.x)*abs(s.y));
  c=mix(c,vec3(1.),g.w);
  c=mix(c,vec3(1.),s.z*sat((1.8-abs(d-1.5*cu))/px+.5));
  c=mix(c,vec3(225.,246.,255.)/255.,.95*uPart.z*(1.-sat((10.-q.y)/260.)));
  return vec4(c*a,a);
}
void main(){
  vec2 q=vec2(at.x*uTurn.x+at.y*uTurn.y,at.y*uTurn.x-at.x*uTurn.y);
  vec4 a=arm(q,uGeoA,uFromA,uToA,uSideA),b=arm(q,uGeoB,uFromB,uToB,uSideB);
  gl_FragColor=(a*(1.-b.a)+b)*uPart.x;
}"""
        private const val MARK = """
uniform vec3 uAt;uniform vec4 uLight;uniform sampler2D uSheet,uShade;
vec4 sheet(vec2 q){return texture2D(uSheet,vec2((q.x+290.)/580.,(q.y+420.)/440.))*step(q.y,20.);}
void main(){
  vec2 q=(at-uAt.xy)/uAt.z;
  vec4 c=sheet(vec2(q.x,-q.y))*uLight.y*sat(1.-q.y/150.)*step(0.,q.y);
  vec4 s=texture2D(uShade,vec2((q.x+290.)/580.,(q.y+420.)/570.))*uLight.z;c=c*(1.-s.a)+s;
  vec4 m=sheet(q);c=c*(1.-m.a)+m;
  gl_FragColor=c*uLight.x;
}"""
    }
}
