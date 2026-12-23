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
import android.opengl.GLES30.*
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
    private var began = 0L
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
                    if (began == 0L) { g.draw(0f); g.draw(.6f); g.draw(2.5f); glFinish(); g.draw(0f); g.show(); Log.i("KITA", "opening prepared in ${(System.nanoTime() - from) / 1_000_000}ms") }
                } catch (e: Exception) { Log.w("KITA", "opening", e); finish(); return@synchronized }
                redraw = true
                clock.removeFrameCallback(this)
                clock.postFrameCallback(this)
            }
        }
    }
    override fun surfaceDestroyed(h: SurfaceHolder) { synchronized(lock) { alive = false; gl?.detach() } }

    override fun doFrame(now: Long) {
        if (ended) return
        if (began == 0L) began = now
        val gap = if (last == 0L) 0f else (now - last) / 1e9f
        if (last != 0L && !resting) gaps.add((gap * 1000).roundToInt())
        last = now
        var t = (now - began) / 1e9f - held
        if (!ready && t > REST) { held += t - REST; t = REST }
        // standing still: nothing changes, so nothing is drawn, and all of the phone's power goes to loading the page
        if (t == REST && resting && !redraw) { clock.postFrameCallback(this); return }
        resting = t == REST; redraw = false
        if (gap > .024f && t < REST) gl?.lighter()
        val leave = clamp((t - FLOOD1) / FADE)
        val ok = synchronized(lock) {
            if (!alive) false else try { gl!!.run { if (t < FLOOD1) draw(t) else leave(leave); show() }; true }
            catch (e: Exception) { Log.w("KITA", "opening", e); finish(); return }
        }
        if (++frames == 3) post(onStart)
        if (t >= FLOOD1 && !opened) { opened = true; post(onOpen) }
        if (leave >= 1f) finish() else if (ok) clock.postFrameCallback(this)
    }

    private fun finish() {
        if (ended) return
        ended = true
        if (frames < 3) post(onStart)
        if (!opened) { opened = true; post(onOpen) }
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
        private var ground = 0; private var mark = 0; private var flood = 0; private var shade = 0
        private var w = 0; private var h = 0
        private var s = 0f; private var u = 0f; private var cx = 0f; private var fy = 0f
        private var cap = 12
        private val geo = FloatArray(MAX * 8); private val from = FloatArray(MAX * 8); private val to = FloatArray(MAX * 8); private val side = FloatArray(MAX * 8); private val turn = FloatArray(MAX * 2)
        private val places = HashMap<String, Int>()

        init {
            val v = IntArray(2)
            check(EGL14.eglInitialize(display, v, 0, v, 1)) { "display" }
            val c = arrayOfNulls<EGLConfig>(1)
            EGL14.eglChooseConfig(display, intArrayOf(EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, 0x40, EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT, EGL14.EGL_NONE), 0, c, 0, 1, v, 0)
            config = checkNotNull(c[0]) { "config" }
            context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
            check(context != EGL14.EGL_NO_CONTEXT) { "context" }
        }

        fun attach(holder: SurfaceHolder, width: Int, height: Int) {
            detach()
            surface = EGL14.eglCreateWindowSurface(display, config, holder.surface, intArrayOf(EGL14.EGL_NONE), 0)
            check(surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(display, surface, surface, context)) { "surface" }
            if (ground == 0) {
                ground = program(GROUND); mark = program(MARK); flood = program(FLOOD)
                val id = IntArray(1); glGenBuffers(1, id, 0); glBindBuffer(GL_ARRAY_BUFFER, id[0])
                val corners = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer().put(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f)).apply { position(0) }
                glBufferData(GL_ARRAY_BUFFER, 32, corners, GL_STATIC_DRAW)
                glEnableVertexAttribArray(0); glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0)
                glEnable(GL_BLEND); glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA)
            }
            if (width != w || height != h) {
                w = width; h = height
                s = min(w * .30f / 320f, h * .17f / 312f); u = s * 320f; cx = w / 2f; fy = h * .5f + 156f * s
                makeShade()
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
            glUniform1f(at(p, "uH"), h.toFloat())
            glUniform4f(at(p, "uBox"), l / w * 2 - 1, 1 - t / h * 2, r / w * 2 - 1, 1 - b / h * 2)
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
            val id = IntArray(1)
            if (shade == 0) { glGenTextures(1, id, 0); shade = id[0] }
            glBindTexture(GL_TEXTURE_2D, shade)
            for (n in intArrayOf(GL_TEXTURE_WRAP_S, GL_TEXTURE_WRAP_T)) glTexParameteri(GL_TEXTURE_2D, n, GL_CLAMP_TO_EDGE)
            for (n in intArrayOf(GL_TEXTURE_MIN_FILTER, GL_TEXTURE_MAG_FILTER)) glTexParameteri(GL_TEXTURE_2D, n, GL_LINEAR)
            GLUtils.texImage2D(GL_TEXTURE_2D, 0, b, 0); b.recycle()
        }

        fun draw(t: Float) {
            val into = clamp((t - IN) / .42f); val come = 1 - (1 - into).pow(3)
            val shown = smooth(into * 2.6f); val drop = -(1 - come) * h * .16f
            val stop = smooth((t - (IN + SPIN * .72f)) / .55f); val land = smooth((t - IN - .22f) / .3f)
            val f = clamp((t - FLOOD0) / (FLOOD1 - FLOOD0))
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
            val p = clamp((t - IN) / SPIN)
            val persp = 1 - p.pow(6); val lit = 1 - p.pow(8)
            // while it is fast, the eye sees several moments together in one frame
            val speed = abs(spin(t + .004f) - spin(t - .004f)) / .008
            val n = (speed * .45).coerceIn(1.0, cap.toDouble()).roundToInt().let { if (it < 4) 1 else it }
            for (i in 0 until n) pose(i, if (n == 1) t else t + (i / (n - 1f) - .5f) / 95f, persp, lit)
            glUseProgram(mark)
            glUniform4fv(at(mark, "uGeo"), n * 2, geo, 0); glUniform4fv(at(mark, "uFrom"), n * 2, from, 0); glUniform4fv(at(mark, "uTo"), n * 2, to, 0)
            glUniform4fv(at(mark, "uSide"), n * 2, side, 0); glUniform2fv(at(mark, "uTurn"), n, turn, 0)
            glUniform1i(at(mark, "uN"), n)
            glUniform3f(at(mark, "uAt"), cx, fy + drop, k * s)
            glUniform4f(at(mark, "uLight"), shown, smooth((t - IN - .42f) / .3f) * (.13f + .12f * stop) * (1 - smooth(f * 1.5f)),
                smooth((t - 1.25f) / .35f) * .9f * (1 - .6f * smooth(f)), smooth((t - 1.55f) / .6f) * .55f + smooth(f) * .45f)
            glUniform1i(at(mark, "uShade"), 0)
            fill(mark, cx - 290 * s * k, fy + drop - 420 * s * k, cx + 290 * s * k, fy + drop + 150 * s * k)
        }

        private fun spin(t: Float): Double {
            val q = clamp((t - IN) / SPIN) - 1.0
            return -(1.36 * q * q * q + .36 * q * q) * TURNS * 2 * PI
        }

        /** One moment of the spin: its two planes, the far one first. */
        private fun pose(i: Int, t: Float, persp: Float, lit: Float) {
            val phi = spin(t); val p = clamp((t - IN) / SPIN)
            val r = sin((t - IN) * 9.0) * .085 * (1.0 - p).pow(1.3)
            turn[i * 2] = cos(r).toFloat(); turn[i * 2 + 1] = sin(r).toFloat()
            val first = if (sin(ARMS[0].angle + phi) <= sin(ARMS[1].angle + phi)) 0 else 1
            for (j in 0..1) {
                val a = ARMS[if (j == 0) first else 1 - first]; val o = (i * 2 + j) * 4
                val th = a.angle + phi; val ct = cos(th); val k = (1 + persp * a.len * sin(th) / 1100).toFloat()
                var x = (a.len * ct).toFloat() * k; if (abs(x) < .05f) x = .05f
                val front = ct * cos(a.angle) > 0
                val dl = ((abs(cos(th + .35)) - abs(cos(a.angle + .35))) * lit).toFloat()
                fun tone(out: FloatArray, v: IntArray, dark: IntArray, d: Float) {
                    for (c in 0..2) {
                        val m = if (front) v[c].toFloat() else v[c] + (dark[c] - v[c]) * d
                        out[o + c] = clamp((if (dl < 0) m + (DARK[c] - m) * -dl * .75f else m + (LIGHT[c] - m) * dl * .8f) / 255f)
                    }
                }
                tone(from, a.from, BACK0, .45f); tone(to, a.to, BACK1, .35f)
                val glint = clamp(cos(th * 2 + .5).toFloat()).pow(14) * lit * .55f
                geo[o] = x; geo[o + 1] = -a.rise * k; geo[o + 2] = HEIGHT * k; geo[o + 3] = glint
                side[o] = if (a.short) .75f else .24f
                side[o + 1] = if (a.short) (if (front) -.5f else -.35f) else (if (front) .22f else .08f)
                side[o + 2] = if (a.short) .5f else .88f
            }
        }
    }

    private class Arm(val len: Double, val angle: Double, val rise: Float, val from: IntArray, val to: IntArray, val short: Boolean)

    companion object {
        const val FLAT = 0xFF1F4ADF.toInt()   // the same as @color/blue
        private const val IN = .10f
        private const val SPIN = 1.50f
        private const val FLOOD0 = 2.05f
        private const val FLOOD1 = 2.70f
        private const val REST = 2.05f
        private const val FADE = .36f
        private const val TURNS = 5
        private const val FOLD = .46
        private const val HEIGHT = 114f
        private const val MAX = 12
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

        private const val VERTEX = """#version 300 es
uniform vec4 uBox;
in vec2 c;
void main(){gl_Position=vec4(mix(uBox.x,uBox.z,c.x),mix(uBox.y,uBox.w,c.y),0.,1.);}"""

        private const val HEAD = """#version 300 es
precision highp float;
uniform float uH;
out vec4 color;
vec2 spot(){return vec2(gl_FragCoord.x,uH-gl_FragCoord.y);}
float grain(){return (fract(52.9829189*fract(dot(gl_FragCoord.xy,vec2(.06711056,.00583715))))-.5)/255.;}
vec4 stop(float a,float r,float g,float b){return vec4(vec3(r,g,b)/255.*a,a);}
vec4 part(vec4 a,vec4 b,float x,float y,float r){return mix(a,b,clamp((r-x)/(y-x),0.,1.));}
"""
        private const val GROUND = """
uniform vec4 uLine,uBack,uFloor;uniform float uMelt;
void main(){
  vec2 p=spot();
  vec3 c=mix(vec3(42.,92.,255.),vec3(18.,51.,184.),clamp(dot(p-uLine.xy,uLine.zw)+.5,0.,1.))/255.;
  c=mix(vec3(31.,74.,223.)/255.,c,uMelt);
  float r=length(p-uBack.xy)/uBack.z;
  if(r<1.&&uBack.w>0.){vec4 g=part(stop(1.,120.,176.,255.),stop(.5,92.,146.,255.),0.,.4,r);g=part(g,vec4(0.),.4,1.,r)*uBack.w;c=c*(1.-g.a)+g.rgb;}
  r=length((p-uFloor.xy)/vec2(uFloor.z,uFloor.z*.17));
  if(r<1.&&uFloor.w>0.){vec4 g=part(stop(1.,214.,242.,255.),stop(.6,140.,205.,255.),0.,.22,r);g=part(g,stop(.2,90.,150.,255.),.22,.6,r);g=part(g,vec4(0.),.6,1.,r)*uFloor.w;c=c*(1.-g.a)+g.rgb;}
  color=vec4(c+grain(),1.);
}"""
        private const val FLOOD = """
uniform vec4 uFlood;uniform vec2 uAlpha;
void main(){
  float r=length((spot()-uFlood.xy)/uFlood.zw);
  vec4 g=part(stop(.92,226.,238.,255.),stop(.66,205.,226.,255.),0.,.24,r);g=part(g,stop(.34,170.,206.,255.),.24,.55,r);
  g=part(g,stop(.1,150.,195.,255.),.55,.8,r);g=part(g,vec4(0.),.8,1.,r)*uAlpha.x;
  vec4 w=stop(uAlpha.y,238.,241.,252.);
  color=g*(1.-w.a)+w;color.rgb+=grain()*color.a;
}"""
        private const val MARK = """
uniform vec4 uGeo[24],uFrom[24],uTo[24],uSide[24];uniform vec2 uTurn[12];uniform int uN;
uniform vec3 uAt;uniform vec4 uLight;uniform sampler2D uShade;
float px;
float sat(float v){return clamp(v,0.,1.);}
vec4 arm(vec2 q,int i){
  vec4 g=uGeo[i],s=uSide[i];float x=g.x,m=q.x*sign(x),u=q.x/x,y2=g.y-g.z;
  float up=(y2+114.)/x,lo=g.y/x,cu=inversesqrt(1.+up*up),d=(q.y+114.-up*q.x)*cu;
  float a=sat(m/px+.5)*sat((abs(x)-m)/px+.5)*sat(d/px+.5)*sat((lo*q.x-q.y)*inversesqrt(1.+lo*lo)/px+.5);
  if(a<=0.)return vec4(0.);
  vec2 v=vec2(x,g.y-g.z*.5);
  vec3 c=mix(uFrom[i].rgb,uTo[i].rgb,sat(dot(q,v)/dot(v,v)));
  c=mix(c,s.y<0.?vec3(6.,20.,82.)/255.:vec3(1.),sat(1.-u/s.x)*abs(s.y));
  c=mix(c,vec3(1.),g.w);
  c=mix(c,vec3(1.),s.z*sat((1.8-abs(d-1.5*cu))/px+.5));
  c=mix(c,vec3(225.,246.,255.)/255.,.95*uLight.w*(1.-sat((10.-q.y)/260.)));
  return vec4(c*a,a);
}
vec4 sweep(vec2 q,int jump){
  vec4 sum=vec4(0.);float n=0.;
  for(int i=0;i<uN;i+=jump){
    vec2 r=uTurn[i];vec2 p=vec2(q.x*r.x+q.y*r.y,q.y*r.x-q.x*r.y);
    vec4 a=arm(p,i*2),b=arm(p,i*2+1);sum+=a*(1.-b.a)+b;n+=1.;
  }
  return sum/n;
}
void main(){
  vec2 q=(spot()-uAt.xy)/uAt.z;px=1./uAt.z;
  vec4 c=vec4(0.);
  if(q.y>0.&&uLight.y>.004)c=sweep(vec2(q.x,-q.y),uN>1?2:1)*uLight.y*sat(1.-q.y/150.);
  if(uLight.z>0.){vec4 s=texture(uShade,vec2((q.x+290.)/580.,(q.y+420.)/570.))*uLight.z;c=c*(1.-s.a)+s;}
  if(q.y<20.){vec4 m=sweep(q,1);c=c*(1.-m.a)+m;}
  color=c*uLight.x;
}"""
    }
}
