package il.yeshiva.nihulkita

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ContentValues
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.PixelCopy
import android.graphics.Bitmap
import android.util.Log
import android.os.SystemClock
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.print.PrintHelper
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * The app: the site's page on the whole screen, under the status bar and the navigation bar.
 * The opening is drawn by the app itself (Opening.kt), and the page loads behind it.
 * Google does not allow signing in inside an app's own page, so signing in opens the browser and comes back.
 */
class Main : Activity() {
    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private var errorBox: View? = null
    private var opening: Opening? = null
    private var asked = false
    private var entered = false; private var uncovered = Build.VERSION.SDK_INT < 31
    private var leftAt = 0L
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingToken: String? = null
    private var pageReady = false
    @Volatile private var ownPage = false
    @Volatile private var topPx = 0
    @Volatile private var bottomPx = 0

    private val density get() = resources.displayMetrics.density
    private fun dp(v: Int) = (v * density).toInt()
    private val prefs get() = getSharedPreferences("app", MODE_PRIVATE)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
        topPx = systemSize("status_bar_height"); bottomPx = systemSize("navigation_bar_height")
        root = FrameLayout(this).apply { setBackgroundColor(Opening.FLAT) }
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            topPx = bars.top; bottomPx = if (keyboard > 0) 0 else bars.bottom
            v.setPadding(0, 0, 0, keyboard)      // the page ends where the keyboard begins
            sendInsets()
            WindowInsetsCompat.CONSUMED
        }
        takeToken(intent)
        if (savedInstanceState != null) uncovered = true      // opened again in place: the phone shows no screen of its own
        Opening.report = ""
        // always, also when the phone has its animations off: battery saving turns them off, and the user works with it on
        opening = Opening(this, onStart = ::openPage, onOpen = ::showApp, onEnd = ::endOpening)
        root.addView(opening, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        if (Build.VERSION.SDK_INT >= 31) splashScreen.setOnExitAnimationListener { it.remove(); uncovered = true; onSeen("uncovered") }
        root.postDelayed({ opening?.begin() }, 1200)  // if the phone never tells that the app is on the screen
        root.postDelayed(::openPage, 1500)
        root.postDelayed({ opening?.go() }, 15000)   // whatever happens, never stay on the opening
    }

    override fun onEnterAnimationComplete() { super.onEnterAnimationComplete(); entered = true; onSeen("entered") }

    private fun onSeen(what: String) {
        Log.i("KITA", what)
        if (entered && uncovered) opening?.begin()
    }

    /** The page starts loading once the opening is already moving. */
    private fun openPage() {
        if (::web.isInitialized || isDestroyed) return
        buildWeb()
        web.alpha = 0f                                   // not drawn while the check spins, or before it is loaded
        root.postDelayed({ if (opening == null) web.alpha = 1f }, 15000)
        web.loadUrl(BuildConfig.HOME)
    }

    /** The page is loaded: it is drawn behind the resting check, and then the light opens onto it. */
    private fun pageLoaded() {
        val o = opening
        if (o == null) { showApp(); return }
        if (asked) return
        asked = true
        web.alpha = 1f
        val from = SystemClock.uptimeMillis()
        web.postVisualStateCallback(1, object : WebView.VisualStateCallback() { override fun onComplete(id: Long) { whenSeen(from) { o.go() } } })
        root.postDelayed({ o.go() }, 6000)                 // only if the drawing is never seen
    }

    /** Android reports the page as drawn while only its background is there, so look at the screen itself: an empty page has one or two colors. */
    private fun whenSeen(from: Long, then: () -> Unit) {
        if (isDestroyed || opening == null) return
        val small = Bitmap.createBitmap(24, 48, Bitmap.Config.ARGB_8888)
        val again = { root.postDelayed({ whenSeen(from, then) }, 40) }
        try {
            PixelCopy.request(window, small, { result ->
                val dots = IntArray(24 * 48); small.getPixels(dots, 0, 24, 0, 0, 24, 48)
                if (result == PixelCopy.SUCCESS && dots.toSet().size > 40) { Log.i("KITA", "page seen after ${SystemClock.uptimeMillis() - from}ms"); then() } else again()
            }, root.handler ?: return)
        } catch (e: IllegalArgumentException) { again() }   // no window to look at right now: the app was left in the middle
    }

    private fun showApp() {
        if (::web.isInitialized) { web.alpha = 1f; web.evaluateJavascript("window.openApp&&openApp()", null) }
    }

    private fun endOpening() { opening?.let { root.removeView(it) }; opening = null }

    @SuppressLint("DiscouragedApi", "InternalInsetResource")
    private fun systemSize(name: String): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }

    private fun sendInsets() {
        if (::web.isInitialized) web.evaluateJavascript("window.setInsets&&setInsets(${topPx / density},${bottomPx / density})", null)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun buildWeb() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        web = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.textZoom = 100
            settings.setSupportZoom(false)
            settings.setSupportMultipleWindows(false)
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            addJavascriptInterface(Bridge(), "KitaApp")
            webViewClient = Client()
            webChromeClient = object : WebChromeClient() {
                override fun onShowFileChooser(view: WebView?, cb: ValueCallback<Array<Uri>>?, params: FileChooserParams?): Boolean {
                    fileCb?.onReceiveValue(null); fileCb = cb
                    // every file is offered: some phones do not know the type of a backup file
                    val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                    return try { startActivityForResult(pick, 1); true } catch (e: Exception) { fileCb = null; false }
                }
            }
        }
        root.addView(web, 0, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != 1) return
        val uri = if (resultCode == RESULT_OK) data?.data else null
        fileCb?.onReceiveValue(uri?.let { arrayOf(it) }); fileCb = null
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeToken(intent)
    }

    /** Google's answer, coming back from the browser. Only an answer to a sign-in that this app started is accepted. */
    private fun takeToken(i: Intent?) {
        if (i?.data?.scheme != "nihulkita") return
        val asked = prefs.getString("state", null)
        val token = i.getStringExtra("token")
        if (asked == null || token.isNullOrEmpty() || i.getStringExtra("state") != asked) return
        prefs.edit().remove("state").apply()
        pendingToken = token
        giveToken()
    }

    private fun giveToken() {
        val t = pendingToken ?: return
        if (!pageReady || !ownPage) return
        pendingToken = null
        web.evaluateJavascript("nativeSignIn(" + JSONObject.quote(t) + ")", null)
    }

    private fun isOwn(u: Uri): Boolean {
        val h = Uri.parse(BuildConfig.HOME)
        return u.scheme == h.scheme && u.authority == h.authority && u.path?.startsWith("/get") != true && u.path?.startsWith("/download") != true
    }

    private fun outside(u: Uri, chromeFirst: Boolean = false) {
        val i = Intent(Intent.ACTION_VIEW, u).addCategory(Intent.CATEGORY_BROWSABLE)
        if (chromeFirst) try { startActivity(Intent(i).setPackage("com.android.chrome")); return } catch (_: Exception) { }
        try { startActivity(i) } catch (_: Exception) { }
    }

    private fun shareFile(name: String): File = File(File(cacheDir, "share").apply { mkdirs() }, File(name).name)

    /** What the page may ask of the phone. Only the app's own site is answered. */
    inner class Bridge {
        @JavascriptInterface fun top(): Float = topPx / density
        @JavascriptInterface fun bottom(): Float = bottomPx / density

        /** Which version this is, and how its last opening went. */
        @JavascriptInterface fun about(): String = BuildConfig.VERSION_NAME + Opening.report

        /** The page is loaded and may be shown; the app answers with openApp() when its opening is over. */
        @JavascriptInterface fun loaded() = runOnUiThread { pageLoaded() }

        /** The opening is over and the app shows: dark icons on the light bottom. */
        @JavascriptInterface fun ready() = runOnUiThread {
            pageReady = true
            WindowCompat.getInsetsController(window, root).isAppearanceLightNavigationBars = true
            giveToken()
        }

        @JavascriptInterface fun signIn() = runOnUiThread {
            if (!ownPage) return@runOnUiThread
            val state = UUID.randomUUID().toString()
            prefs.edit().putString("state", state).apply()
            outside(Uri.parse(BuildConfig.HOME).buildUpon().appendQueryParameter("signin", state).build(), true)
        }

        @JavascriptInterface fun share(name: String, mime: String, base64: String) {
            if (!ownPage) return
            val f = shareFile(name)
            f.writeBytes(Base64.decode(base64, Base64.DEFAULT))
            val uri = FileProvider.getUriForFile(this@Main, "il.yeshiva.nihulkita.files", f)
            val send = Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            send.clipData = ClipData.newRawUri(null, uri)
            runOnUiThread { startActivity(Intent.createChooser(send, null)) }
        }

        /** Saves to the phone's Downloads folder. */
        @JavascriptInterface fun save(name: String, mime: String, base64: String): Boolean {
            if (!ownPage) return false
            if (Build.VERSION.SDK_INT < 29) { share(name, mime, base64); return true }
            return try {
                val v = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, name)
                    put(MediaStore.Downloads.MIME_TYPE, mime)
                    put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(Base64.decode(base64, Base64.DEFAULT)) }
                true
            } catch (e: Exception) { false }
        }

        @JavascriptInterface fun print(base64: String) {
            if (!ownPage) return
            val b = Base64.decode(base64, Base64.DEFAULT)
            val bmp = BitmapFactory.decodeByteArray(b, 0, b.size) ?: return
            runOnUiThread { PrintHelper(this@Main).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap(getString(R.string.app_name), bmp) }
        }
    }

    private inner class Client : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            if (!request.isForMainFrame || isOwn(request.url)) return false
            outside(request.url)
            return true
        }
        override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
            ownPage = url != null && isOwn(Uri.parse(url)); pageReady = false
        }
        override fun onPageFinished(view: WebView, url: String?) = sendInsets()
        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) showError()
        }
        /** Android closed the page to free memory: open it again instead of closing the app. */
        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            root.removeView(view); view.destroy()
            buildWeb(); web.loadUrl(BuildConfig.HOME)
            return true
        }
    }

    /** Only when the very first opening has no internet; later the page opens from its saved copy. */
    private fun showError() {
        if (errorBox != null) return
        opening?.stop(); endOpening(); web.alpha = 1f
        web.visibility = View.INVISIBLE
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(dp(32), 0, dp(32), 0) }
        box.addView(TextView(this).apply { text = "אין חיבור לאינטרנט"; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setTypeface(typeface, android.graphics.Typeface.BOLD) })
        box.addView(TextView(this).apply { text = "בפתיחה הראשונה צריך אינטרנט. אחר כך האפליקציה נפתחת גם בלי."; textSize = 16f; setTextColor(Color.WHITE); gravity = Gravity.CENTER; setPadding(0, dp(10), 0, dp(24)) })
        box.addView(Button(this).apply {
            text = "ניסיון נוסף"; textSize = 16f; isAllCaps = false; setTextColor(Color.parseColor("#1A4FD8")); stateListAnimator = null
            background = GradientDrawable().apply { cornerRadius = dp(18).toFloat(); setColor(Color.WHITE) }
            setOnClickListener { root.removeView(box); errorBox = null; web.visibility = View.VISIBLE; web.loadUrl(BuildConfig.HOME) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)))
        errorBox = box
        root.addView(box, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    /** Back closes what is open in the app; from the main screen the app steps aside and stays ready. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (errorBox == null && ::web.isInitialized && web.canGoBack()) web.goBack() else finish()   // closed for real: the next opening is a whole one, with the newest page
    }

    /** After a long while away the app opens anew, so an update of the site is not left waiting. Everything is saved as it is marked. */
    override fun onStop() { super.onStop(); leftAt = SystemClock.elapsedRealtime() }
    override fun onStart() {
        super.onStart()
        if (leftAt != 0L && opening == null && errorBox == null && SystemClock.elapsedRealtime() - leftAt > BuildConfig.AWAY) { web.visibility = View.INVISIBLE; root.post { recreate() } }
        leftAt = 0L
    }

    override fun onDestroy() {
        opening?.stop()
        if (::web.isInitialized) { root.removeView(web); web.destroy() }
        super.onDestroy()
    }
}
