package com.example.screentranslator

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private var pendingConfigJson: String = "{}"

    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        proceedOverlayAndCapture()
    }

    private val screenCaptureLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK && result.data != null) {
            val serviceIntent = Intent(this, ScreenTranslatorService::class.java).apply {
                action = ScreenTranslatorService.ACTION_START
                putExtra(ScreenTranslatorService.EXTRA_RESULT_CODE, result.resultCode)
                putExtra(ScreenTranslatorService.EXTRA_DATA, result.data)
                putExtra(ScreenTranslatorService.EXTRA_CONFIG, pendingConfigJson)
            }
            ContextCompat.startForegroundService(this, serviceIntent)
            updateWebStatus("เปิดปุ่มลอยแล้ว! สลับไปแอปหรือเกมที่ต้องการ แล้วแตะปุ่ม 'แปล' ได้เลย")
            moveTaskToBack(true)
        } else {
            updateWebStatus("ยกเลิกการจับภาพหน้าจอ กรุณากดเริ่มใหม่และเลือก 'ทั้งหน้าจอ (Entire screen)'")
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = WebViewClient()
            addJavascriptInterface(AndroidOverlayBridge(), "AndroidOverlay")
            loadUrl("file:///android_asset/index.html")
        }
        setContentView(webView)
    }

    inner class AndroidOverlayBridge {
        @JavascriptInterface
        fun startOverlay(configJson: String) {
            pendingConfigJson = configJson
            runOnUiThread { checkPermissionsAndStart() }
        }

        @JavascriptInterface
        fun updateConfig(configJson: String) {
            pendingConfigJson = configJson
            if (ScreenTranslatorService.isRunning) {
                val intent = Intent(this@MainActivity, ScreenTranslatorService::class.java).apply {
                    action = ScreenTranslatorService.ACTION_UPDATE_CONFIG
                    putExtra(ScreenTranslatorService.EXTRA_CONFIG, configJson)
                }
                startService(intent)
            }
        }

        @JavascriptInterface
        fun stopOverlay() {
            runOnUiThread {
                stopService(Intent(this@MainActivity, ScreenTranslatorService::class.java))
            }
        }
    }

    private fun checkPermissionsAndStart() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        proceedOverlayAndCapture()
    }

    private fun proceedOverlayAndCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(
                this,
                "กรุณาเปิดสิทธิ์ 'แสดงทับแอปอื่น' ให้ Screen Translator V2",
                Toast.LENGTH_LONG
            ).show()
            updateWebStatus("กรุณาเปิดสิทธิ์ 'แสดงทับแอปอื่น' แล้วกลับมาแตะปุ่มเริ่มอีกครั้ง")
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
            return
        }

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        screenCaptureLauncher.launch(mpManager.createScreenCaptureIntent())
    }

    private fun updateWebStatus(message: String) {
        val escaped = message.replace("\\", "\\\\").replace("'", "\\'")
        runOnUiThread {
            webView.evaluateJavascript("window.onNativeStatus && window.onNativeStatus('$escaped');", null)
        }
    }
}
