package com.moozu.boxshell

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * 大屏播放界面（横屏、常亮、全屏）：当前歌曲、下一首、已点数量、包房号、联网状态；真实媒体画在底层 SurfaceView 上，
 * 没有媒体时显示"正在播放：歌名 – 歌手"占位画面和进度。
 *
 * 遥控器：确认 = 暂停 / 继续，右 = 切歌，左 = 重唱，下 = 原唱 / 伴唱，频道 +/- = 升降调（见 [RemoteKeys]）；
 * 进设置：3 秒内连按 5 次"上"、长按菜单键、遥控器"设置"键，或触屏连点左上角 5 次。返回键不退出。
 */
class PlayerActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private val gesture = SecretGesture()
    private lateinit var surface: SurfaceView
    private lateinit var room: TextView
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var sub: TextView
    private lateinit var next: TextView
    private lateinit var hint: TextView

    private val refresh = object : Runnable {
        override fun run() {
            render()
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BoxPrefs(this).isConfigured()) {
            startActivity(Intent(this, SettingsActivity::class.java))
            finish()
            return
        }
        BoxService.start(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
            or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY)

        surface = SurfaceView(this)
        surface.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(h: SurfaceHolder) { Box.surface = h; Box.driver?.setDisplay(h) }
            override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, hh: Int) {}
            override fun surfaceDestroyed(h: SurfaceHolder) { Box.surface = null; Box.driver?.setDisplay(null) }
        })
        fun text(size: Float, color: Int = Color.WHITE) = TextView(this).apply {
            textSize = size; setTextColor(color); gravity = Gravity.CENTER
            setShadowLayer(6f, 0f, 0f, Color.BLACK)
        }
        room = text(22f, Color.rgb(255, 200, 80)).apply { gravity = Gravity.START }
        status = text(16f, Color.LTGRAY).apply { gravity = Gravity.END }
        title = text(48f)
        sub = text(26f, Color.LTGRAY)
        next = text(24f, Color.rgb(160, 220, 255))
        hint = text(14f, Color.GRAY).apply { text = getString(R.string.key_hint) }

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(room, LinearLayout.LayoutParams(0, -2, 1f))
            addView(status, LinearLayout.LayoutParams(0, -2, 1f))
        }
        val center = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(title); addView(sub); addView(next)
        }
        val pad = (24 * resources.displayMetrics.density).toInt()
        val overlay = FrameLayout(this).apply {
            setPadding(pad, pad, pad, pad)
            addView(top, FrameLayout.LayoutParams(-1, -2, Gravity.TOP))
            addView(center, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
            addView(hint, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
        }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(Color.rgb(16, 18, 36))
            addView(surface, FrameLayout.LayoutParams(-1, -1))
            addView(overlay, FrameLayout.LayoutParams(-1, -1))
        })
    }

    override fun onResume() {
        super.onResume()
        handler.post(refresh)
    }

    override fun onPause() {
        handler.removeCallbacks(refresh)
        super.onPause()
    }

    private fun render() {
        val cfg = Box.config
        val e = Box.engine
        if (e == null) {
            title.text = getString(R.string.starting)
            return
        }
        val v = e.view()
        if (v.rejected != null) {
            // 云端明确拒绝（已停用 / 密钥失效）：不再重试，提示重新绑定
            room.text = getString(R.string.room, cfg?.roomLabel?.ifBlank { null } ?: (v.roomId?.toString() ?: "—"))
            status.text = getString(R.string.stopped_sync)
            title.text = getString(R.string.device_revoked)
            sub.text = getString(R.string.device_revoked_hint, v.rejected)
            next.text = ""
            return
        }
        room.text = getString(R.string.room, cfg?.roomLabel?.ifBlank { null } ?: (v.roomId?.toString() ?: "—"))
        status.text = getString(if (v.online) R.string.online else R.string.offline) +
            (if (!v.online && v.lastLog.isNotBlank()) "\n" + v.lastLog else "")
        val now = v.nowPlaying
        val media = Box.driver?.playingMedia == true
        if (now == null) {
            title.text = getString(if (v.sessionId == null) R.string.idle else R.string.empty_queue)
            sub.text = ""
        } else {
            // 真实媒体时歌名缩到上方不挡画面；占位时居中大字
            title.text = if (media) "" else getString(R.string.now_playing, now.title ?: "—", now.artist ?: "—")
            val state = buildList {
                if (v.paused) add(getString(R.string.paused))
                add(getString(if (v.vocal == "ORIGINAL") R.string.vocal_original else R.string.vocal_accompaniment))
                if (v.pitch != 0) add(getString(R.string.pitch, if (v.pitch > 0) "+${v.pitch}" else "${v.pitch}"))
                if (v.durationMs > 0) add("${fmt(v.positionMs)} / ${fmt(v.durationMs)}")
            }.joinToString("  ·  ")
            sub.text = if (media) getString(R.string.now_playing, now.title ?: "—", now.artist ?: "—") + "\n" + state else state
        }
        next.text = (v.next?.let { getString(R.string.next, it.title ?: "—", it.artist ?: "—") } ?: getString(R.string.no_next)) +
            "    " + getString(R.string.queued, v.queued)
    }

    private fun fmt(ms: Long) = "%d:%02d".format(ms / 60_000, ms / 1000 % 60)

    private fun openSettings() = startActivity(Intent(this, SettingsActivity::class.java))

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        when (keyCode) {
            RemoteKeys.DPAD_UP -> {
                if (gesture.hit(SystemClock.uptimeMillis())) openSettings()
                return true
            }
            RemoteKeys.SETTINGS -> { openSettings(); return true }
            RemoteKeys.MENU -> { event.startTracking(); return true }
            KeyEvent.KEYCODE_BACK -> return true // 返回键不退出
        }
        val action = RemoteKeys.map(keyCode) ?: return super.onKeyDown(keyCode, event)
        if (event.repeatCount == 0) Box.engine?.remote(action)
        render()
        return true
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == RemoteKeys.MENU) {
            openSettings()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    @Suppress("DEPRECATION", "MissingSuperCall")
    override fun onBackPressed() {
        // 包房大屏不允许退出
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN) {
            val corner = 120 * resources.displayMetrics.density
            if (ev.x < corner && ev.y < corner) {
                if (gesture.hit(SystemClock.uptimeMillis())) openSettings()
            } else {
                Box.engine?.remote(RemoteAction.TOGGLE_PAUSE) // 触屏点画面 = 暂停 / 继续
                render()
            }
        }
        return true
    }
}
