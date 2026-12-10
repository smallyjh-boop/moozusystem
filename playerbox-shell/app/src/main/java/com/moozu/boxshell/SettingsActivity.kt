package com.moozu.boxshell

import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions

/**
 * 设置页（首次启动自动进入；之后在播放界面用隐藏手势进入）：云端地址、租户、门店、设备编号、设备密钥（只存本机加密存储，
 * 已保存时不回显，留空表示不改）、包房号、曲库媒体地址模板、占位时长；可扫登记二维码一次填好。遥控器方向键可逐项操作。
 *
 * 批量装机：adb shell am start -n com.moozu.boxshell/.SettingsActivity --es bind '<登记二维码内容>' [--es room V301]
 */
class SettingsActivity : ComponentActivity() {

    private lateinit var prefs: BoxPrefs
    private lateinit var saved: BoxConfig
    private lateinit var base: EditText
    private lateinit var tenant: EditText
    private lateinit var store: EditText
    private lateinit var device: EditText
    private lateinit var secret: EditText
    private lateinit var room: EditText
    private lateinit var media: EditText
    private lateinit var placeholder: EditText
    private lateinit var status: TextView
    /** 扫码 / adb 带来的新密钥（不显示在界面上） */
    private var pendingSecret: String? = null

    private val scan = registerForActivityResult(ScanContract()) { r -> r.contents?.let { applyBindCode(it) } }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = BoxPrefs(this)
        saved = prefs.load()
        val pad = (16 * resources.displayMetrics.density).toInt()
        fun field(hint: Int, value: String, type: Int = InputType.TYPE_CLASS_TEXT) = EditText(this).apply {
            this.hint = getString(hint); setText(value); inputType = type; isSingleLine = true
        }
        base = field(R.string.base_hint, saved.baseUrl, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        tenant = field(R.string.tenant_hint, saved.tenantId, InputType.TYPE_CLASS_NUMBER)
        store = field(R.string.store_hint, saved.storeId, InputType.TYPE_CLASS_NUMBER)
        device = field(R.string.device_hint, saved.deviceCode)
        secret = field(
            if (saved.secret.isBlank()) R.string.secret_hint else R.string.secret_saved_hint, "",
            InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        )
        room = field(R.string.room_hint, saved.roomLabel)
        media = field(R.string.media_hint, saved.mediaUrlTemplate, InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
        placeholder = field(R.string.placeholder_hint, saved.placeholderSeconds.toString(), InputType.TYPE_CLASS_NUMBER)
        status = TextView(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            addView(TextView(this@SettingsActivity).apply { text = getString(R.string.settings_title); textSize = 20f })
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
                addView(button(R.string.scan) {
                    scan.launch(ScanOptions().setPrompt(getString(R.string.scan)).setBeepEnabled(false))
                })
            }
            listOf(
                R.string.base_label to base, R.string.tenant_label to tenant, R.string.store_label to store,
                R.string.device_label to device, R.string.secret_label to secret, R.string.room_label to room,
                R.string.media_label to media, R.string.placeholder_label to placeholder,
            ).forEach { (label, view) ->
                addView(TextView(this@SettingsActivity).apply { text = getString(label) })
                addView(view)
            }
            addView(button(R.string.save) { save() })
            addView(button(R.string.battery) { requestBatteryWhitelist() })
            addView(button(R.string.overlay) { requestOverlay() })
            addView(status)
        }
        setContentView(ScrollView(this).apply { addView(box) })

        intent.getStringExtra("bind")?.let { code ->
            intent.getStringExtra("room")?.let { room.setText(it) }
            if (applyBindCode(code)) save()
        }
    }

    override fun onResume() {
        super.onResume()
        val pm = getSystemService(PowerManager::class.java)
        status.text = getString(
            R.string.status, yesNo(pm.isIgnoringBatteryOptimizations(packageName)), yesNo(Settings.canDrawOverlays(this))
        ) + (Box.engine?.rejected?.let { "\n" + getString(R.string.status_revoked, it) } ?: "")
    }

    private fun yesNo(b: Boolean) = getString(if (b) R.string.yes else R.string.no)

    private fun button(label: Int, onClick: () -> Unit) =
        Button(this).apply { text = getString(label); setOnClickListener { onClick() } }

    private fun current(): BoxConfig = BoxConfig(
        baseUrl = base.text.toString(), tenantId = tenant.text.toString(), storeId = store.text.toString(),
        deviceCode = device.text.toString(),
        secret = secret.text.toString().ifBlank { pendingSecret ?: saved.secret },
        mediaUrlTemplate = media.text.toString(),
        placeholderSeconds = placeholder.text.toString().toIntOrNull() ?: -1,
        roomLabel = room.text.toString().trim(),
    )

    private fun applyBindCode(code: String): Boolean {
        val c = BoxConfig.parseBindCode(code, current())
        if (c == null) {
            status.text = getString(R.string.bind_invalid)
            return false
        }
        base.setText(c.baseUrl); tenant.setText(c.tenantId); store.setText(c.storeId); device.setText(c.deviceCode)
        room.setText(c.roomLabel)
        pendingSecret = c.secret
        secret.setText("")
        return true
    }

    private fun save() {
        val c = current()
        val errors = c.validate()
        val views = mapOf(
            BoxConfig.Field.BASE_URL to base, BoxConfig.Field.TENANT to tenant, BoxConfig.Field.STORE to store,
            BoxConfig.Field.DEVICE to device, BoxConfig.Field.SECRET to secret, BoxConfig.Field.MEDIA to media,
            BoxConfig.Field.PLACEHOLDER to placeholder, BoxConfig.Field.ROOM to room,
        )
        views.values.forEach { it.error = null }
        if (errors.isNotEmpty()) {
            errors.forEach { views[it]?.error = getString(R.string.invalid) }
            views[errors.first()]?.requestFocus()
            return
        }
        prefs.save(c.normalized())
        BoxService.restart(this)
        startActivity(Intent(this, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    @SuppressLint("BatteryLife")
    private fun requestBatteryWhitelist() {
        try {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            status.text = getString(R.string.manual)
        }
    }

    private fun requestOverlay() {
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        } catch (e: Exception) {
            status.text = getString(R.string.manual)
        }
    }
}
