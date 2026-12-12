package com.example.screentranslator

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale
import kotlin.math.roundToInt

class MainActivity : Activity() {

    companion object {
        private const val REQ_MEDIA_PROJECTION = 1001
        private const val REQ_NOTIFICATIONS = 1002
        private const val PREFS_NAME = "screen_translator_prefs"
    }

    private var mode = "tap"
    private var bgStyle = "auto"
    private var bgOpacity = 0.95f
    private var fontScale = 1.0f
    private var autoIntervalMs = 500L

    private lateinit var statusText: TextView
    private lateinit var toggleButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadPrefs()
        setContentView(buildUi())
        updateStatusUi(ScreenTranslatorService.isRunning)
    }

    override fun onResume() {
        super.onResume()
        updateStatusUi(ScreenTranslatorService.isRunning)
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
            isFillViewport = true
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(32))
        }

        val title = TextView(this).apply {
            text = "Screen Translator V2"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            setTypeface(null, Typeface.BOLD)
        }
        root.addView(title)

        statusText = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(0, dp(6), 0, dp(18))
        }
        root.addView(statusText)

        toggleButton = Button(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTypeface(null, Typeface.BOLD)
            isAllCaps = false
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener {
                if (ScreenTranslatorService.isRunning) {
                    stopService(Intent(this@MainActivity, ScreenTranslatorService::class.java))
                    updateStatusUi(false)
                    toast("หยุดการทำงานแล้ว")
                } else {
                    requestStartTranslator()
                }
            }
        }
        root.addView(toggleButton, marginParams(bottom = dp(20)))

        // โหมดการแปล
        root.addView(sectionLabel("โหมดการแปล"))
        val modeGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val idTap = View.generateViewId()
        val idAuto = View.generateViewId()
        modeGroup.addView(styledRadio(idTap, "กดปุ่มเพื่อแปล"))
        modeGroup.addView(styledRadio(idAuto, "แปลอัตโนมัติ"))
        modeGroup.check(if (mode == "auto") idAuto else idTap)
        modeGroup.setOnCheckedChangeListener { _, checkedId ->
            mode = if (checkedId == idAuto) "auto" else "tap"
            sendConfigUpdate()
        }
        root.addView(cardContainer(modeGroup), marginParams(bottom = dp(14)))

        // สไตล์พื้นหลังคำแปล
        root.addView(sectionLabel("สีพื้นหลังกล่องคำแปล"))
        val bgGroup = RadioGroup(this).apply { orientation = RadioGroup.HORIZONTAL }
        val idBgAuto = View.generateViewId()
        val idBgDark = View.generateViewId()
        val idBgLight = View.generateViewId()
        bgGroup.addView(styledRadio(idBgAuto, "อัตโนมัติ"))
        bgGroup.addView(styledRadio(idBgDark, "มืด"))
        bgGroup.addView(styledRadio(idBgLight, "สว่าง"))
        bgGroup.check(
            when (bgStyle) {
                "dark" -> idBgDark
                "light" -> idBgLight
                else -> idBgAuto
            }
        )
        bgGroup.setOnCheckedChangeListener { _, checkedId ->
            bgStyle = when (checkedId) {
                idBgDark -> "dark"
                idBgLight -> "light"
                else -> "auto"
            }
            sendConfigUpdate()
        }
        root.addView(cardContainer(bgGroup), marginParams(bottom = dp(14)))

        // ความทึบพื้นหลัง (60% - 100%)
        val opacityLabel = sectionLabel("ความทึบพื้นหลัง: ${(bgOpacity * 100).roundToInt()}%")
        root.addView(opacityLabel)
        val opacitySeek = SeekBar(this).apply {
            max = 40
            progress = ((bgOpacity - 0.6f) * 100f).roundToInt().coerceIn(0, 40)
            setOnSeekBarChangeListener(simpleSeekListener { p ->
                bgOpacity = (60 + p) / 100f
                opacityLabel.text = "ความทึบพื้นหลัง: ${(bgOpacity * 100).roundToInt()}%"
                sendConfigUpdate()
            })
        }
        root.addView(cardContainer(opacitySeek), marginParams(bottom = dp(14)))

        // ขนาดตัวอักษร (75% - 130%)
        val fontLabel = sectionLabel("ขนาดตัวอักษร: ${(fontScale * 100).roundToInt()}%")
        root.addView(fontLabel)
        val fontSeek = SeekBar(this).apply {
            max = 55
            progress = ((fontScale - 0.75f) * 100f).roundToInt().coerceIn(0, 55)
            setOnSeekBarChangeListener(simpleSeekListener { p ->
                fontScale = (75 + p) / 100f
                fontLabel.text = "ขนาดตัวอักษร: ${(fontScale * 100).roundToInt()}%"
                sendConfigUpdate()
            })
        }
        root.addView(cardContainer(fontSeek), marginParams(bottom = dp(14)))

        // รอบเวลาแปลอัตโนมัติ (0.1 - 5.0 วินาที)
        val intervalLabel = sectionLabel(
            "รอบเวลาแปลอัตโนมัติ: ${String.format(Locale.US, "%.1f", autoIntervalMs / 1000f)} วินาที"
        )
        root.addView(intervalLabel)
        val intervalSeek = SeekBar(this).apply {
            max = 49
            progress = ((autoIntervalMs - 100L) / 100L).toInt().coerceIn(0, 49)
            setOnSeekBarChangeListener(simpleSeekListener { p ->
                autoIntervalMs = 100L + (p * 100L)
                intervalLabel.text =
                    "รอบเวลาแปลอัตโนมัติ: ${String.format(Locale.US, "%.1f", autoIntervalMs / 1000f)} วินาที"
                sendConfigUpdate()
            })
        }
        root.addView(cardContainer(intervalSeek), marginParams(bottom = dp(18)))

        val hint = TextView(this).apply {
            text = "วิธีใช้งาน:\n" +
                "• กดปุ่ม \"เริ่มแปลหน้าจอ\" และอนุญาตสิทธิ์แสดงทับแอปอื่น + บันทึกหน้าจอ\n" +
                "• ลากปุ่ม ≡ เพื่อย้ายตำแหน่งปุ่มลอย\n" +
                "• ในโหมดออโต้ กดค้างที่ปุ่ม \"ออโต้\" เพื่อบังคับแปลหน้าจอทันที\n" +
                "• แตะ ✕ เพื่อล้างคำแปล หรือกดค้าง ✕ เพื่อปิดปุ่มลอย"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dp(4).toFloat(), 1f)
        }
        root.addView(hint)

        scroll.addView(root)
        return scroll
    }

    private fun requestStartTranslator() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            toast("กรุณาเปิดสิทธิ์แสดงทับแอปอื่นก่อน")
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATIONS)
            return
        }

        launchMediaProjection()
    }

    private fun launchMediaProjection() {
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        @Suppress("DEPRECATION")
        startActivityForResult(mpManager.createScreenCaptureIntent(), REQ_MEDIA_PROJECTION)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_NOTIFICATIONS) {
            launchMediaProjection()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_MEDIA_PROJECTION) {
            if (resultCode == RESULT_OK && data != null) {
                val serviceIntent = Intent(this, ScreenTranslatorService::class.java).apply {
                    action = ScreenTranslatorService.ACTION_START
                    putExtra(ScreenTranslatorService.EXTRA_RESULT_CODE, resultCode)
                    putExtra(ScreenTranslatorService.EXTRA_DATA, data)
                    putExtra(ScreenTranslatorService.EXTRA_CONFIG, buildConfigJson())
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(serviceIntent)
                } else {
                    startService(serviceIntent)
                }
                updateStatusUi(true)
                toast("เริ่มทำงานแล้ว! แตะปุ่มลอยเพื่อแปลหน้าจอ")
            } else {
                toast("ยกเลิกการอนุญาตบันทึกหน้าจอ")
            }
        }
    }

    private fun updateStatusUi(running: Boolean) {
        if (running) {
            statusText.text = "สถานะ: กำลังทำงาน"
            statusText.setTextColor(Color.parseColor("#34D399"))
            toggleButton.text = "หยุดการทำงาน"
            toggleButton.setTextColor(Color.WHITE)
            toggleButton.background = roundedBg("#EF4444", 14)
        } else {
            statusText.text = "สถานะ: ปิดอยู่"
            statusText.setTextColor(Color.parseColor("#94A3B8"))
            toggleButton.text = "เริ่มแปลหน้าจอ"
            toggleButton.setTextColor(Color.parseColor("#0B1120"))
            toggleButton.background = roundedBg("#38BDF8", 14)
        }
    }

    private fun buildConfigJson(): String {
        return JSONObject().apply {
            put("mode", mode)
            put("bgStyle", bgStyle)
            put("bgOpacity", bgOpacity.toDouble())
            put("fontScale", fontScale.toDouble())
            put("intervalMs", autoIntervalMs)
        }.toString()
    }

    private fun sendConfigUpdate() {
        savePrefs()
        if (!ScreenTranslatorService.isRunning) return
        val intent = Intent(this, ScreenTranslatorService::class.java).apply {
            action = ScreenTranslatorService.ACTION_UPDATE_CONFIG
            putExtra(ScreenTranslatorService.EXTRA_CONFIG, buildConfigJson())
        }
        startService(intent)
    }

    private fun loadPrefs() {
        val prefs = getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        mode = prefs.getString("mode", "tap") ?: "tap"
        bgStyle = prefs.getString("bgStyle", "auto") ?: "auto"
        bgOpacity = prefs.getFloat("bgOpacity", 0.95f).coerceIn(0.6f, 1f)
        fontScale = prefs.getFloat("fontScale", 1.0f).coerceIn(0.75f, 1.3f)
        autoIntervalMs = prefs.getLong("intervalMs", 500L).coerceIn(100L, 5000L)
    }

    private fun savePrefs() {
        getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("mode", mode)
            .putString("bgStyle", bgStyle)
            .putFloat("bgOpacity", bgOpacity)
            .putFloat("fontScale", fontScale)
            .putLong("intervalMs", autoIntervalMs)
            .apply()
    }

    private fun sectionLabel(label: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.parseColor("#E2E8F0"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(null, Typeface.BOLD)
            setPadding(0, 0, 0, dp(6))
        }
    }

    private fun styledRadio(viewId: Int, label: String): RadioButton {
        return RadioButton(this).apply {
            id = viewId
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(4), dp(4), dp(14), dp(4))
        }
    }

    private fun cardContainer(child: View): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg("#1E293B", 12)
            addView(child)
        }
    }

    private fun roundedBg(hexColor: String, radiusDp: Int): GradientDrawable {
        return GradientDrawable().apply {
            setColor(Color.parseColor(hexColor))
            cornerRadius = dp(radiusDp).toFloat()
        }
    }

    private fun marginParams(bottom: Int = 0): LinearLayout.LayoutParams {
        return LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = bottom }
    }

    private fun simpleSeekListener(onChanged: (Int) -> Unit): SeekBar.OnSeekBarChangeListener {
        return object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) onChanged(progress)
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        }
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).roundToInt()
    }
}
