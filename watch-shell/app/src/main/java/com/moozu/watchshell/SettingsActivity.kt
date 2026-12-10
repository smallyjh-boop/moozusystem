package com.moozu.watchshell

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * 设置页（首次启动自动进入；之后在主界面左上角连点 5 下进入）：输入或扫码填手表版页面地址、圆屏、始终常亮，
 * 以及申请电池优化白名单、悬浮窗（开机自动打开页面）。
 * 批量装机可直接带参数：adb shell am start -n com.moozu.watchshell/.SettingsActivity --es url <地址> [--ez round true]
 */
class SettingsActivity : ComponentActivity() {

    private lateinit var prefs: Prefs
    private lateinit var urlInput: EditText
    private lateinit var round: CheckBox
    private lateinit var alwaysOn: CheckBox
    private lateinit var status: TextView

    private val scan = registerForActivityResult(ScanContract()) { r ->
        r.contents?.let { urlInput.setText(it) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        val pad = (12 * resources.displayMetrics.density).toInt()
        urlInput = EditText(this).apply {
            hint = getString(R.string.url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setText(prefs.url ?: "")
        }
        round = CheckBox(this).apply { text = getString(R.string.round); isChecked = prefs.round }
        alwaysOn = CheckBox(this).apply { text = getString(R.string.always_on); isChecked = prefs.alwaysOn }
        status = TextView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@SettingsActivity).apply { text = getString(R.string.settings_title); textSize = 16f })
            addView(urlInput)
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                addView(button(R.string.scan) {
                    scan.launch(ScanOptions().setPrompt(getString(R.string.scan)).setBeepEnabled(false))
                })
            }
            addView(round)
            addView(alwaysOn)
            addView(button(R.string.save) { save() })
            addView(button(R.string.battery) { requestBatteryWhitelist() })
            addView(button(R.string.overlay) { requestOverlay() })
            addView(status)
        }
        setContentView(ScrollView(this).apply { addView(box) })

        // adb 批量装机：带 url 参数直接保存并打开页面
        intent.getStringExtra("url")?.let {
            urlInput.setText(it)
            if (intent.hasExtra("round")) round.isChecked = intent.getBooleanExtra("round", false)
            if (intent.hasExtra("always_on")) alwaysOn.isChecked = intent.getBooleanExtra("always_on", false)
            save()
        }
    }

    override fun onResume() {
        super.onResume()
        val pm = getSystemService(PowerManager::class.java)
        status.text = getString(
            R.string.status,
            yesNo(pm.isIgnoringBatteryOptimizations(packageName)),
            yesNo(Settings.canDrawOverlays(this))
        )
    }

    private fun yesNo(b: Boolean) = getString(if (b) R.string.yes else R.string.no)

    private fun button(label: Int, onClick: () -> Unit) =
        Button(this).apply { text = getString(label); setOnClickListener { onClick() } }

    private fun save() {
        val url = WatchConfig.normalizeUrl(urlInput.text.toString())
        if (url == null) {
            urlInput.error = getString(R.string.url_invalid)
            return
        }
        prefs.url = url
        prefs.round = round.isChecked
        prefs.alwaysOn = alwaysOn.isChecked
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryWhitelist() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun requestOverlay() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            status.text = getString(R.string.overlay_manual)
        }
    }
}
