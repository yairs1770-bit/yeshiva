package il.yeshiva.nihulkita

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import android.view.Choreographer
import android.view.SurfaceHolder
import android.view.SurfaceView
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
 * The same drawing as the site's own opening (foldEngine in index.html), but here it has a surface and a thread
 * of its own, so it starts with the app and loading the page behind it cannot make it stutter.
 * It rests on the standing check until the page is ready (see go), and only then the light opens.
 */
@SuppressLint("ViewConstructor")
class Opening(context: Context, private val onStart: () -> Unit, private val onOpen: () -> Unit, private val onEnd: () -> Unit) :
    SurfaceView(context), SurfaceHolder.Callback, Choreographer.FrameCallback {

    private val thread = HandlerThread("opening", Process.THREAD_PRIORITY_DISPLAY).apply { start() }
    private val hand = Handler(thread.looper)
    private lateinit var clock: Choreographer
    private val lock = Any()
    private var alive = false          // the surface can be drawn on
    @Volatile private var ready = false // the page is loaded and drawn
    private var began = 0L
    private var held = 0f              // how long it rested, waiting for the page
    private var last = 0L
    private var started = false
    private var resting = false
    private var redraw = false
    private var opened = false
    private var ended = false
    private val gaps = ArrayList<Int>()
    private var scene: Scene? = null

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
        hand.post {
            synchronized(lock) { alive = true }
            redraw = true
            if (scene?.w != w || scene?.h != hgt) scene = Scene(w, hgt)
            clock.removeFrameCallback(this)
            clock.postFrameCallback(this)
        }
    }
    override fun surfaceDestroyed(h: SurfaceHolder) { synchronized(lock) { alive = false } }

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
        if (gap > .024f && t < REST) scene?.lighter()
        val leave = clamp((t - FLOOD1) / FADE)
        val ok = synchronized(lock) {
            if (!alive) false else try {
                val c = holder.surface.lockHardwareCanvas()
                try { if (t < FLOOD1) scene!!.draw(c, t) else scene!!.leave(c, leave) } finally { holder.surface.unlockCanvasAndPost(c) }
                true
            } catch (e: Exception) { Log.w("KITA", "opening", e); ended = true; false }
        }
        if (!started) { started = true; post(onStart) }
        if (t >= FLOOD1 && !opened) { opened = true; post(onOpen) }
        if (leave >= 1f) ended = true
        if (ended) {
            if (!opened) { opened = true; post(onOpen) }
            Log.i("KITA", "opening: ${gaps.size} frames, longest ${gaps.maxOrNull()}ms, over 34ms: ${gaps.count { it > 34 }}, rested ${(held * 1000).roundToInt()}ms")
            post(onEnd); thread.quitSafely()
        } else if (ok) clock.postFrameCallback(this)
    }

    /** The app is closing in the middle. */
    fun stop() { synchronized(lock) { alive = false }; hand.post { ended = true; thread.quitSafely() } }

    /** Everything that is drawn, by the time since the start. Sizes are in pixels. */
    private class Scene(val w: Int, val h: Int) {
        private val s = min(w * .30f / 320f, h * .17f / 312f)
        private val u = s * 320f
        private val cx = w / 2f
        private val fy = h * .5f + 156f * s
        private val left = cx - 290f * s
        private val right = cx + 290f * s
        private val top = fy - 420f * s
        private val bottom = fy + 150f * s
        private val arms = arrayOf(
            Arm(118.0 / cos(FOLD), PI + FOLD, 114f, intArrayOf(108, 157, 255), intArrayOf(74, 127, 255), true),
            Arm(202.0 / cos(FOLD), -FOLD, 198f, intArrayOf(56, 168, 255), intArrayOf(156, 241, 255), false))
        private val ground = Paint(Paint.DITHER_FLAG).apply {
            val a = Math.toRadians(155.0); val half = (abs(w * sin(a)) + abs(h * cos(a))) / 2
            val dx = (sin(a) * half).toFloat(); val dy = (-cos(a) * half).toFloat()
            shader = LinearGradient(w / 2f - dx, h / 2f - dy, w / 2f + dx, h / 2f + dy, 0xFF2A5CFF.toInt(), 0xFF1233B8.toInt(), Shader.TileMode.CLAMP)
        }
        private val back = glow(floatArrayOf(0f, .4f, 1f), argb(1f, 120, 176, 255), argb(.5f, 92, 146, 255), argb(0f, 70, 120, 255))
        private val floor = glow(floatArrayOf(0f, .22f, .6f, 1f), argb(1f, 214, 242, 255), argb(.6f, 140, 205, 255), argb(.2f, 90, 150, 255), argb(0f, 80, 140, 255))
        private val flood = glow(floatArrayOf(0f, .24f, .55f, .8f, 1f), argb(.92f, 226, 238, 255), argb(.66f, 205, 226, 255), argb(.34f, 170, 206, 255), argb(.1f, 150, 195, 255), argb(0f, 150, 195, 255))
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.6f * s }
        private val path = Path()
        private val layer = Paint()
        private val part = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD) }
        private val mask = Paint().apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            shader = LinearGradient(0f, fy, 0f, bottom, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        }
        private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
        private val shade: Bitmap = Bitmap.createBitmap((right - left).toInt(), (bottom - top).toInt(), Bitmap.Config.ARGB_8888).also { b ->
            val c = Canvas(b); c.translate(-left, -top + 14f * s)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = argb(.6f, 6, 20, 82); maskFilter = BlurMaskFilter(22f * s, BlurMaskFilter.Blur.NORMAL) }
            c.translate(cx, fy)
            val both = Path()
            for (a in arms) { val x = (a.len * cos(a.angle)).toFloat() * s; shape(x, -a.rise * s, HEIGHT * s, HEIGHT * s); both.addPath(path) }
            c.drawPath(both, p)
        }
        private var cap = 12

        /** A frame came late: fewer blur steps, never fewer frames. */
        fun lighter() { if (cap > 4) cap -= 2 }

        fun draw(c: Canvas, t: Float) {
            c.drawColor(FLAT)
            ground.alpha = (smooth(t / .3f) * 255).roundToInt()  // the phone's own opening is flat blue: melt from it
            c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), ground)
            val into = clamp((t - IN) / .42f); val come = 1 - (1 - into).pow(3)
            val shown = smooth(into * 2.6f); val drop = -(1 - come) * h * .16f
            val stop = smooth((t - (IN + SPIN * .72f)) / .55f); val land = smooth((t - IN - .22f) / .3f)
            val f = clamp((t - FLOOD0) / (FLOOD1 - FLOOD0))
            light(c, back, cx + 14 * s, fy - 150 * s + drop, u * 1.25f, u * 1.25f, shown * (.58f + .14f * stop))
            val r = u * (.62f + .35f * stop + .9f * smooth(f))
            light(c, floor, cx, fy, r, r * .17f, clamp(land * .2f + stop * .38f + smooth(f * 1.4f) * .4f))
            if (shown > 0f) {
                c.save(); c.translate(0f, drop); val k = .62f + .38f * come; c.scale(k, k, cx, fy)
                check(c, t, stop, f, shown); c.restore()
            }
            if (f > 0f) {
                val big = u * .25f + (hypot(w.toFloat(), h.toFloat()) * 1.3f - u * .25f) * f.pow(2.1f)
                light(c, flood, cx, fy, big, big * (.3f + .7f * smooth(f * 1.5f)), smooth(f * 1.7f))
                c.drawColor(argb(smooth((f - .36f) / .6f), 238, 241, 252))
            }
        }

        /** By now all is light: it melts and uncovers the app. */
        fun leave(c: Canvas, p: Float) {
            c.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            c.drawColor(argb((1 - p).pow(2), 238, 241, 252))
        }

        private fun light(c: Canvas, p: Paint, x: Float, y: Float, rx: Float, ry: Float, a: Float) {
            if (a <= .002f) return
            p.alpha = (clamp(a) * 255).roundToInt()
            c.save(); c.translate(x, y); c.scale(rx, ry); c.drawRect(-1f, -1f, 1f, 1f, p); c.restore()
        }

        private fun check(c: Canvas, t: Float, stop: Float, f: Float, shown: Float) {
            val p = clamp((t - IN) / SPIN)
            val persp = 1 - p.pow(6); val lit = 1 - p.pow(8)
            val glow = smooth((t - 1.55f) / .6f) * .55f + smooth(f) * .45f
            val speed = abs(spin(t + .004f) - spin(t - .004f)) / .008
            val n = (speed * .45).coerceIn(1.0, cap.toDouble()).roundToInt().let { if (it < 4) 1 else it }
            layer.alpha = (shown * 255).roundToInt()
            c.saveLayer(left, top, right, bottom, layer)
            val mirror = smooth((t - IN - .42f) / .3f) * (.13f + .12f * stop) * (1 - smooth(f * 1.5f))
            if (mirror > .004f) {
                layer.alpha = (mirror * 255).roundToInt()
                c.saveLayer(left, fy, right, bottom, layer)
                c.save(); c.scale(1f, -1f, cx, fy); sweep(c, t, min(n, 6), persp, lit, glow); c.restore()
                c.drawRect(left, fy, right, bottom, mask)
                c.restore()
            }
            val sd = smooth((t - 1.25f) / .35f)
            if (sd > 0) { picture.alpha = (sd * .9f * (1 - .6f * smooth(f)) * 255).roundToInt(); c.drawBitmap(shade, left, top, picture) }
            sweep(c, t, n, persp, lit, glow)
            c.restore()
        }

        /** The check as the eye sees it in one frame: while it is fast, several moments together. */
        private fun sweep(c: Canvas, t: Float, n: Int, persp: Float, lit: Float, glow: Float) {
            if (n == 1) { pose(c, t, persp, lit, glow); return }
            c.saveLayer(left, top, right, bottom, null)
            for (i in 0 until n) {
                part.alpha = ((i + 1) * 255 / n) - (i * 255 / n)
                c.saveLayer(left, top, right, bottom, part)
                pose(c, t + (i / (n - 1f) - .5f) / 95f, persp, lit, glow)
                c.restore()
            }
            c.restore()
        }

        private fun spin(t: Float): Double {
            val q = clamp((t - IN) / SPIN) - 1.0
            return -((1.36) * q * q * q + .36 * q * q) * TURNS * 2 * PI
        }

        private fun pose(c: Canvas, t: Float, persp: Float, lit: Float, glow: Float) {
            val phi = spin(t); val p = clamp((t - IN) / SPIN)
            c.save(); c.translate(cx, fy)
            c.rotate(Math.toDegrees(sin((t - IN) * 9.0) * .085 * (1.0 - p).pow(1.3)).toFloat())
            val first = if (sin(arms[0].angle + phi) <= sin(arms[1].angle + phi)) 0 else 1
            arm(c, arms[first], phi, persp, lit, glow); arm(c, arms[1 - first], phi, persp, lit, glow)
            c.restore()
        }

        private fun shape(x: Float, y1: Float, h0: Float, h1: Float) {
            path.rewind(); path.moveTo(0f, 0f); path.lineTo(x, y1); path.lineTo(x, y1 - h1); path.lineTo(0f, -h0); path.close()
        }

        private fun paint(c: Canvas, x0: Float, y0: Float, x1: Float, y1: Float, a: Int, b: Int) {
            fill.shader = LinearGradient(x0, y0, x1, y1, a, b, Shader.TileMode.CLAMP); c.drawPath(path, fill)
        }

        private fun arm(c: Canvas, a: Arm, phi: Double, persp: Float, lit: Float, glow: Float) {
            val th = a.angle + phi; val ct = cos(th); val z = a.len * sin(th)
            val k = (1 + persp * z / 1100).toFloat()
            var x = (a.len * ct).toFloat() * k * s; if (abs(x) < .01f) x = .01f
            val front = ct * cos(a.angle) > 0
            val y1 = -a.rise * k * s; val h0 = HEIGHT * s; val h1 = HEIGHT * k * s
            shape(x, y1, h0, h1)
            val dl = ((abs(cos(th + .35)) - abs(cos(a.angle + .35))) * lit).toFloat()
            fun tone(v: IntArray, dark: IntArray, d: Float): Int {
                var m = if (front) v else mix(v, dark, d)
                m = if (dl < 0) mix(m, DARK, -dl * .75f) else mix(m, LIGHT, dl * .8f)
                return Color.rgb(m[0].coerceIn(0, 255), m[1].coerceIn(0, 255), m[2].coerceIn(0, 255))
            }
            paint(c, 0f, 0f, x, y1 - h1 * .5f, tone(a.from, BACK0, .45f), tone(a.to, BACK1, .35f))
            if (a.short) paint(c, x * .75f, 0f, 0f, 0f, argb(0f, 6, 20, 82), argb(if (front) .5f else .35f, 6, 20, 82))
            else paint(c, x * .24f, 0f, 0f, 0f, argb(0f, 255, 255, 255), argb(if (front) .22f else .08f, 255, 255, 255))
            val glint = clamp(cos(th * 2 + .5).toFloat()).pow(14) * lit * .55f
            if (glint > .01f) { fill.shader = null; fill.color = argb(glint, 255, 255, 255); c.drawPath(path, fill); fill.color = Color.BLACK }
            c.save(); c.clipPath(path)
            edge.color = argb(if (a.short) .5f else .88f, 255, 255, 255)
            c.drawLine(0f, -h0 + 1.5f * s, x, y1 - h1 + 1.5f * s, edge); c.restore()
            if (glow > 0) paint(c, 0f, 10 * s, 0f, -250 * s, argb(.95f * glow, 225, 246, 255), argb(0f, 225, 246, 255))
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
        private val DARK = intArrayOf(10, 28, 120)
        private val LIGHT = intArrayOf(235, 250, 255)
        private val BACK0 = intArrayOf(20, 54, 190)
        private val BACK1 = intArrayOf(30, 80, 225)
        private fun clamp(v: Float) = max(0f, min(1f, v))
        private fun smooth(v: Float): Float { val t = clamp(v); return t * t * (3 - 2 * t) }
        private fun argb(a: Float, r: Int, g: Int, b: Int) = Color.argb((clamp(a) * 255).roundToInt(), r, g, b)
        private fun mix(a: IntArray, b: IntArray, t: Float) = IntArray(3) { (a[it] + (b[it] - a[it]) * t).roundToInt() }
        private fun glow(at: FloatArray, vararg colors: Int) = Paint(Paint.DITHER_FLAG).apply { shader = RadialGradient(0f, 0f, 1f, colors, at, Shader.TileMode.CLAMP) }
    }
}
