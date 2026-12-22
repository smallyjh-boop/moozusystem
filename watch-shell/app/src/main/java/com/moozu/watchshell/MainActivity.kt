package com.moozu.watchshell

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import java.lang.ref.WeakReference

/**
 * 全屏 WebView 打开手表版页面，注入 JS 桥 MoozuWatch.vibrate(ms) / MoozuWatch.keepScreenOn(bool)。
 * 断网（主页面加载失败）时显示"网络断开，正在重连"，每 5 秒或网络恢复时重试；连续失败约 10 秒且存有断网入口
 * （页面在线时用 MoozuWatch.saveOfflineEntry 存的店内网关技师页）时改开网关页，网络恢复后由网关页自己跳回来。
 * 左上角连点 5 下进入设置页。
 */
class MainActivity : ComponentActivity() {

    companion object {
        @Volatile
        private var current: WeakReference<MainActivity>? = null

        /** 前台服务 / 定时唤醒调用：让页面立即查一次"我的钟"（熄屏时浏览器会节流页面计时器） */
        fun tick() {
            val a = current?.get() ?: return
            a.runOnUiThread {
                if (a.loaded) a.webView.evaluateJavascript("window.MoozuWatchTick&&window.MoozuWatchTick()", null)
            }
        }
    }

    private lateinit var prefs: Prefs
    private lateinit var webView: WebView
    private lateinit var offline: TextView
    private val handler = Handler(Looper.getMainLooper())
    private var loadedUrl: String? = null
    private var loadFailed = false
    private var mainFails = 0
    private var onOfflineEntry = false
    private var entryFailedAt = Long.MIN_VALUE / 2
    private var loaded = false
    private var clockActive = false
    private var cornerTaps = 0
    private var cornerFirstTap = 0L
    private var netCallback: ConnectivityManager.NetworkCallback? = null
    private val retry = Runnable { loadPage(force = true) }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        if (prefs.pageUrl() == null) {
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
            return
        }
        webView = WebView(this).apply {
            setBackgroundColor(Color.BLACK)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.mediaPlaybackRequiresUserGesture = false
            addJavascriptInterface(Bridge(this@MainActivity), "MoozuWatch")
            // 熄屏 / 不可见时渲染进程仍保持重要优先级，轮询不被系统挂起
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
            webViewClient = Client()
        }
        offline = TextView(this).apply {
            text = getString(R.string.offline)
            setTextColor(Color.WHITE)
            setBackgroundColor(0xE0101018.toInt())
            textSize = 18f
            gravity = Gravity.CENTER
            visibility = View.GONE
        }
        val corner = View(this).apply { setOnClickListener { onCornerTap() } }
        val size = (56 * resources.displayMetrics.density).toInt()
        setContentView(FrameLayout(this).apply {
            addView(webView, FrameLayout.LayoutParams(-1, -1))
            addView(offline, FrameLayout.LayoutParams(-1, -1))
            addView(corner, FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START))
        })
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) webView.goBack() // 不退出 App
            }
        })
        hideSystemBars()
        WatchService.start(this)
        watchNetwork()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
        loadPage(force = true)
    }

    override fun onResume() {
        super.onResume()
        current = WeakReference(this)
        hideSystemBars()
        applyScreen()
        loadPage(force = false) // 设置页改了地址时重新加载
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        netCallback?.let { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(it) }
        if (current?.get() === this) current = null
        super.onDestroy()
    }

    private fun loadPage(force: Boolean) {
        val url = prefs.pageUrl() ?: return
        if (!force && url == loadedUrl) return
        loadedUrl = url
        loadFailed = false
        loaded = false
        handler.removeCallbacks(retry)
        val entry = prefs.offlineEntry
        onOfflineEntry = WatchConfig.useOfflineEntry(mainFails, entry, SystemClock.elapsedRealtime() - entryFailedAt)
        if (onOfflineEntry && entry != null) {
            // 先清空再打开：同一地址只有 # 不同时 WebView 不会重新加载
            webView.loadUrl("about:blank")
            webView.loadUrl(entry)
        } else {
            webView.loadUrl(url)
        }
    }

    private fun showOffline() {
        loadFailed = true
        if (onOfflineEntry) {
            entryFailedAt = SystemClock.elapsedRealtime()
            onOfflineEntry = false
        } else {
            mainFails++
        }
        offline.visibility = View.VISIBLE
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, 5000)
    }

    private fun watchNetwork() {
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { if (offline.visibility == View.VISIBLE) loadPage(force = true) }
            }
        }
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(cb)
        netCallback = cb
    }

    /** 有钟时常亮；空闲时允许熄屏（除非设置了始终常亮） */
    private fun applyScreen() {
        if (clockActive || prefs.alwaysOn) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun vibrate(ms: Long) {
        val v: Vibrator = if (Build.VERSION.SDK_INT >= 31) {
            getSystemService(VibratorManager::class.java).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        v.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
        // 熄屏时点亮屏幕 10 秒，让技师看到提醒内容
        val pm = getSystemService(PowerManager::class.java)
        if (!pm.isInteractive) {
            @Suppress("DEPRECATION")
            pm.newWakeLock(
                PowerManager.SCREEN_BRIGHT_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "moozu:alert"
            ).acquire(10_000)
        }
    }

    private fun hideSystemBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)
        }
    }

    private fun onCornerTap() {
        val now = System.currentTimeMillis()
        if (now - cornerFirstTap > 3000) {
            cornerFirstTap = now
            cornerTaps = 0
        }
        if (++cornerTaps >= 5) {
            cornerTaps = 0
            startActivity(Intent(this, SettingsActivity::class.java))
        }
    }

    private inner class Client : WebViewClient() {
        override fun onPageFinished(view: WebView, url: String) {
            if (!loadFailed && url != "about:blank") {
                loaded = true
                mainFails = 0
                offline.visibility = View.GONE
            }
        }

        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
            if (request.isForMainFrame) showOffline()
        }

        override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, resp: WebResourceResponse) {
            if (request.isForMainFrame && resp.statusCode >= 500) showOffline()
        }
    }

    /** 注入页面的 JS 桥（在 WebView 的后台线程调用） */
    class Bridge(activity: MainActivity) {
        private val ref = WeakReference(activity)

        @JavascriptInterface
        fun vibrate(ms: Long) {
            val a = ref.get() ?: return
            a.runOnUiThread { a.vibrate(WatchConfig.clampVibrate(ms)) }
        }

        /** 手表版页面在线时存断网入口；空串 = 清掉（退出登录、门店没有网关） */
        @JavascriptInterface
        fun saveOfflineEntry(url: String) {
            val a = ref.get() ?: return
            a.runOnUiThread { a.prefs.offlineEntry = url }
        }

        @JavascriptInterface
        fun keepScreenOn(on: Boolean) {
            val a = ref.get() ?: return
            a.runOnUiThread {
                a.clockActive = on
                a.applyScreen()
            }
        }
    }
}
