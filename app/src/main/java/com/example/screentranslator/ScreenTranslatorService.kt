package com.example.screentranslator

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class ScreenTranslatorService : Service() {

    companion object {
        const val ACTION_START = "ACTION_START"
        const val ACTION_UPDATE_CONFIG = "ACTION_UPDATE_CONFIG"
        const val EXTRA_RESULT_CODE = "EXTRA_RESULT_CODE"
        const val EXTRA_DATA = "EXTRA_DATA"
        const val EXTRA_CONFIG = "EXTRA_CONFIG"

        private const val CHANNEL_ID = "screen_translator_v2_channel"
        private const val NOTIFICATION_ID = 2001

        @Volatile
        var isRunning: Boolean = false
    }

    private data class DetectedBlock(
        val screenRect: RectF,
        val englishText: String,
        val lineCount: Int,
        val bgColor: Int,
        val textColor: Int
    )

    private data class TranslatedBlock(
        val screenRect: RectF,
        val thaiText: String,
        val lineCount: Int,
        val bgColor: Int,
        val textColor: Int
    )

    private lateinit var windowManager: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var overlayView: InPlaceOverlayView? = null
    private var controlBarView: LinearLayout? = null
    private var controlBarParams: WindowManager.LayoutParams? = null
    private var actionButton: TextView? = null

    private var textRecognizer: TextRecognizer? = null
    private var translator: Translator? = null

    private var screenWidth: Int = 1080
    private var screenHeight: Int = 2400
    private var captureWidth: Int = 540
    private var captureHeight: Int = 1200

    private var mode: String = "tap"
    private var bgStyle: String = "auto"
    private var bgOpacity: Float = 0.95f
    private var fontScale: Float = 1.0f
    private var autoIntervalMs: Long = 2000L

    private var isAutoPaused: Boolean = false
    private var isModelReady: Boolean = false
    private val isScanning = AtomicBoolean(false)

    private val autoScanRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || mode != "auto") return
            if (!isAutoPaused && isModelReady && !isScanning.get()) {
                triggerFullScreenTranslation()
            }
            mainHandler.postDelayed(this, autoIntervalMs)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        captureThread = HandlerThread("InPlaceCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)
        initMlKit()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE_CONFIG -> {
                intent.getStringExtra(EXTRA_CONFIG)?.let { applyConfig(it) }
            }
            ACTION_START -> {
                intent.getStringExtra(EXTRA_CONFIG)?.let { applyConfig(it) }
                startForegroundNotification()
                isRunning = true

                val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
                val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(EXTRA_DATA)
                }

                if (resultCode != Activity.RESULT_OK || resultData == null) {
                    stopSelf()
                    return START_NOT_STICKY
                }

                setupFullScreenOverlay()
                setupControlBar()
                startScreenCapture(resultCode, resultData)
                refreshModeSchedule()
            }
        }
        return START_NOT_STICKY
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!isRunning) return
        overlayView?.clearBlocks()
        mainHandler.postDelayed({ updateCaptureSurfaceSize() }, 300L)
    }

    private fun initMlKit() {
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.THAI)
            .build()
        translator = Translation.getClient(options)

        val conditions = DownloadConditions.Builder().build()
        translator?.downloadModelIfNeeded(conditions)
            ?.addOnSuccessListener {
                isModelReady = true
                mainHandler.post {
                    Toast.makeText(this, "พร้อมแปลทั้งหน้าจอแล้ว!", Toast.LENGTH_SHORT).show()
                }
            }
            ?.addOnFailureListener {
                isModelReady = false
                mainHandler.post {
                    Toast.makeText(
                        this,
                        "โหลดชุดภาษาไทยไม่สำเร็จ กรุณาเชื่อมต่อเน็ตครั้งแรก",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
    }

    private fun startForegroundNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "แปลภาษาทั้งหน้าจอ V2",
                NotificationManager.IMPORTANCE_LOW
            )
            manager.createNotificationChannel(channel)
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screen Translator V2 กำลังทำงาน")
            .setContentText("แตะปุ่มลอยเพื่อแปลทั้งหน้าจอทับตำแหน่งเดิม")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun applyConfig(configJson: String) {
        try {
            val json = JSONObject(configJson)
            mode = json.optString("mode", mode)
            bgStyle = json.optString("bgStyle", bgStyle)
            bgOpacity = json.optDouble("bgOpacity", bgOpacity.toDouble()).toFloat().coerceIn(0.6f, 1f)
            fontScale = json.optDouble("fontScale", fontScale.toDouble()).toFloat().coerceIn(0.75f, 1.3f)
            autoIntervalMs = json.optLong("intervalMs", autoIntervalMs).coerceIn(1200L, 5000L)
            overlayView?.fontScaleFactor = fontScale
            refreshModeSchedule()
        } catch (_: Exception) {
        }
    }

    private fun refreshModeSchedule() {
        mainHandler.removeCallbacks(autoScanRunnable)
        updateActionButtonLabel()
        if (isRunning && mode == "auto" && !isAutoPaused) {
            mainHandler.postDelayed(autoScanRunnable, 600L)
        }
    }

    private fun updateActionButtonLabel(busy: Boolean = false) {
        mainHandler.post {
            val btn = actionButton ?: return@post
            btn.text = when {
                busy -> "..."
                mode == "auto" -> if (isAutoPaused) "พัก" else "ออโต้"
                else -> "แปล"
            }
        }
    }

    private fun setupFullScreenOverlay() {
        if (overlayView != null) return

        val view = InPlaceOverlayView(this).apply {
            fontScaleFactor = fontScale
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        overlayView = view
        windowManager.addView(view, params)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControlBar() {
        if (controlBarView != null) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(5), dp(6), dp(5))
            background = GradientDrawable().apply {
                setColor(Color.argb(225, 15, 23, 42))
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1), Color.parseColor("#38BDF8"))
            }
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(12)
            y = dp(140)
        }

        // ปุ่มลากย้ายตำแหน่ง
        val dragHandle = TextView(this).apply {
            text = "≡"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }

        var startX = 0
        var startY = 0
        var touchStartX = 0f
        var touchStartY = 0f

        dragHandle.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = params.x
                    startY = params.y
                    touchStartX = event.rawX
                    touchStartY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = startX + (event.rawX - touchStartX).roundToInt()
                    params.y = startY + (event.rawY - touchStartY).roundToInt()
                    try {
                        windowManager.updateViewLayout(container, params)
                    } catch (_: Exception) {
                    }
                    true
                }
                else -> false
            }
        }

        // ปุ่มแปลทั้งหน้าจอ / เปิด-พักออโต้
        val translateBtn = TextView(this).apply {
            text = if (mode == "auto") "ออโต้" else "แปล"
            setTextColor(Color.parseColor("#0B1120"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#38BDF8"))
                cornerRadius = dp(16).toFloat()
            }
            setOnClickListener {
                if (!isModelReady) {
                    Toast.makeText(
                        this@ScreenTranslatorService,
                        "กำลังโหลดชุดภาษาไทย กรุณารอสักครู่...",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                if (mode == "auto") {
                    isAutoPaused = !isAutoPaused
                    if (isAutoPaused) {
                        overlayView?.clearBlocks()
                    }
                    refreshModeSchedule()
                } else {
                    triggerFullScreenTranslation()
                }
            }
        }

        // ปุ่มล้างคำแปล (กดค้างเพื่อปิดแอป)
        val clearBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener {
                overlayView?.clearBlocks()
            }
            setOnLongClickListener {
                Toast.makeText(this@ScreenTranslatorService, "ปิดตัวแปลภาษาแล้ว", Toast.LENGTH_SHORT).show()
                stopSelf()
                true
            }
        }

        container.addView(dragHandle)
        container.addView(translateBtn)
        container.addView(clearBtn)

        actionButton = translateBtn
        controlBarView = container
        controlBarParams = params
        windowManager.addView(container, params)
    }

    @Suppress("DEPRECATION")
    private fun getRealScreenSize(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.currentWindowMetrics.bounds
            bounds.width() to bounds.height()
        } else {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun computeCaptureDimensions(): Pair<Int, Int> {
        val (rawW, rawH) = getRealScreenSize()
        screenWidth = rawW.coerceAtLeast(1)
        screenHeight = rawH.coerceAtLeast(1)

        val maxSide = max(screenWidth, screenHeight)
        val scale = min(1f, 1080f / maxSide)
        val w = (((screenWidth * scale).toInt() / 2) * 2).coerceAtLeast(2)
        val h = (((screenHeight * scale).toInt() / 2) * 2).coerceAtLeast(2)
        return w to h
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        releaseCaptureResources()

        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }
        }, mainHandler)

        val (w, h) = computeCaptureDimensions()
        captureWidth = w
        captureHeight = h

        imageReader = ImageReader.newInstance(captureWidth, captureHeight, PixelFormat.RGBA_8888, 2)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenTranslatorV2Display",
            captureWidth,
            captureHeight,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
    }

    private fun updateCaptureSurfaceSize() {
        val (w, h) = computeCaptureDimensions()
        if (w == captureWidth && h == captureHeight) return

        try {
            captureWidth = w
            captureHeight = h
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            imageReader = newReader
            virtualDisplay?.resize(w, h, resources.displayMetrics.densityDpi)
            virtualDisplay?.surface = newReader.surface
            oldReader?.close()
        } catch (_: Exception) {
        }
    }

    private fun triggerFullScreenTranslation() {
        if (!isScanning.compareAndSet(false, true)) return
        updateActionButtonLabel(busy = true)

        // ซ่อนคำแปลเก่าชั่วเสี้ยววินาที เพื่อให้จับภาพหน้าจอจริงได้สะอาดไม่ซ้อนคำแปลเก่า
        mainHandler.post {
            overlayView?.visibility = View.INVISIBLE
        }

        captureHandler?.post {
            try {
                imageReader?.acquireLatestImage()?.close()
            } catch (_: Exception) {
            }

            captureHandler?.postDelayed({
                grabFrameAndProcess(retriesLeft = 2)
            }, 130L)
        } ?: finishScan()
    }

    private fun grabFrameAndProcess(retriesLeft: Int) {
        val reader = imageReader
        if (reader == null) {
            restoreOverlayVisibility()
            finishScan()
            return
        }

        val image = try {
            reader.acquireLatestImage()
        } catch (_: Exception) {
            null
        }

        if (image == null) {
            if (retriesLeft > 0) {
                captureHandler?.postDelayed({ grabFrameAndProcess(retriesLeft - 1) }, 70L)
            } else {
                restoreOverlayVisibility()
                finishScan()
            }
            return
        }

        val bitmap: Bitmap? = try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val rowPadding = rowStride - pixelStride * captureWidth
            val fullWidth = captureWidth + rowPadding / pixelStride

            val fullBitmap = Bitmap.createBitmap(fullWidth, captureHeight, Bitmap.Config.ARGB_8888)
            fullBitmap.copyPixelsFromBuffer(buffer)

            val safeWidth = captureWidth.coerceAtMost(fullBitmap.width)
            if (safeWidth == fullBitmap.width) {
                fullBitmap
      
