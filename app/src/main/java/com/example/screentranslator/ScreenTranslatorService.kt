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
    private var actionButton: TextView? = null

    private var textRecognizer: TextRecognizer? = null
    private var translator: Translator? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var captureWidth = 540
    private var captureHeight = 1200

    private var mode = "tap"
    private var bgStyle = "auto"
    private var bgOpacity = 0.95f
    private var fontScale = 1.0f
    private var autoIntervalMs = 2000L

    private var isAutoPaused = false
    private var isModelReady = false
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
        textRecognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

        val options = TranslatorOptions.Builder()
            .setSourceLanguage(TranslateLanguage.ENGLISH)
            .setTargetLanguage(TranslateLanguage.THAI)
            .build()
        translator = Translation.getClient(options)
        translator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
            ?.addOnSuccessListener {
                isModelReady = true
                toast("พร้อมแปลทั้งหน้าจอแล้ว!")
            }
            ?.addOnFailureListener {
                isModelReady = false
                toast("โหลดชุดภาษาไทยไม่สำเร็จ กรุณาต่อเน็ตครั้งแรก")
            }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE_CONFIG -> intent.getStringExtra(EXTRA_CONFIG)?.let { applyConfig(it) }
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

    private fun startForegroundNotification() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "แปลภาษาทั้งหน้าจอ V2", NotificationManager.IMPORTANCE_LOW)
            )
        }
        val openIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Screen Translator V2 กำลังทำงาน")
            .setContentText("แตะปุ่มลอยเพื่อแปลทั้งหน้าจอทับตำแหน่งเดิม")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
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
        } catch (_: Exception) {}
    }

    private fun refreshModeSchedule() {
        mainHandler.removeCallbacks(autoScanRunnable)
        updateActionButtonLabel(false)
        if (isRunning && mode == "auto" && !isAutoPaused) {
            mainHandler.postDelayed(autoScanRunnable, 600L)
        }
    }

    private fun updateActionButtonLabel(busy: Boolean) {
        mainHandler.post {
            actionButton?.text = when {
                busy -> "..."
                mode == "auto" -> if (isAutoPaused) "พัก" else "ออโต้"
                else -> "แปล"
            }
        }
    }

    private fun setupFullScreenOverlay() {
        if (overlayView != null) return
        val view = InPlaceOverlayView(this).apply { fontScaleFactor = fontScale }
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
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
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

        val dragHandle = TextView(this).apply {
            text = "≡"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        var sx = 0; var sy = 0; var tx = 0f; var ty = 0f
        dragHandle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = params.x; sy = params.y; tx = e.rawX; ty = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    params.x = sx + (e.rawX - tx).roundToInt()
                    params.y = sy + (e.rawY - ty).roundToInt()
                    try { windowManager.updateViewLayout(container, params) } catch (_: Exception) {}
                    true
                }
                else -> false
            }
        }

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
                if (!isModelReady) { toast("กำลังโหลดชุดภาษาไทย กรุณารอสักครู่..."); return@setOnClickListener }
                if (mode == "auto") {
                    isAutoPaused = !isAutoPaused
                    if (isAutoPaused) overlayView?.clearBlocks()
                    refreshModeSchedule()
                } else {
                    triggerFullScreenTranslation()
                }
            }
        }

        val clearBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { overlayView?.clearBlocks() }
            setOnLongClickListener { toast("ปิดตัวแปลภาษาแล้ว"); stopSelf(); true }
        }

        container.addView(dragHandle)
        container.addView(translateBtn)
        container.addView(clearBtn)
        actionButton = translateBtn
        controlBarView = container
        windowManager.addView(container, params)
    }

    @Suppress("DEPRECATION")
    private fun computeCaptureDimensions(): Pair<Int, Int> {
        val (rawW, rawH) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager.currentWindowMetrics.bounds
            b.width() to b.height()
        } else {
            val dm = DisplayMetrics()
            windowManager.defaultDisplay.getRealMetrics(dm)
            dm.widthPixels to dm.heightPixels
        }
        screenWidth = rawW.coerceAtLeast(1)
        screenHeight = rawH.coerceAtLeast(1)
        val scale = min(1f, 1080f / max(screenWidth, screenHeight))
        return (((screenWidth * scale).toInt() / 2) * 2).coerceAtLeast(2) to
            (((screenHeight * scale).toInt() / 2) * 2).coerceAtLeast(2)
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        releaseCaptureResources()
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)?.apply {
            registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { mainHandler.post { stopSelf() } }
            }, mainHandler)
        }
        val (w, h) = computeCaptureDimensions()
        captureWidth = w; captureHeight = h
        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenTranslatorV2Display", w, h, resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, imageReader?.surface, null, captureHandler
        )
    }

    private fun updateCaptureSurfaceSize() {
        val (w, h) = computeCaptureDimensions()
        if (w == captureWidth && h == captureHeight) return
        try {
            captureWidth = w; captureHeight = h
            val oldReader = imageReader
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
            imageReader = newReader
            virtualDisplay?.resize(w, h, resources.displayMetrics.densityDpi)
            virtualDisplay?.surface = newReader.surface
            oldReader?.close()
        } catch (_: Exception) {}
    }

    private fun triggerFullScreenTranslation() {
        if (!isScanning.compareAndSet(false, true)) return
        updateActionButtonLabel(true)
        mainHandler.post { overlayView?.visibility = View.INVISIBLE }
        captureHandler?.post {
            try { imageReader?.acquireLatestImage()?.close() } catch (_: Exception) {}
            captureHandler?.postDelayed({ grabFrameAndProcess(2) }, 130L)
        } ?: finishScan()
    }

    private fun grabFrameAndProcess(retriesLeft: Int) {
        val image = try { imageReader?.acquireLatestImage() } catch (_: Exception) { null }
        if (image == null) {
            if (retriesLeft > 0) captureHandler?.postDelayed({ grabFrameAndProcess(retriesLeft - 1) }, 70L)
            else { restoreOverlayVisibility(); finishScan() }
            return
        }

        val bitmap: Bitmap? = try {
            val plane = image.planes[0]
            val fullW = captureWidth + (plane.rowStride - plane.pixelStride * captureWidth) / plane.pixelStride
            val full = Bitmap.createBitmap(fullW, captureHeight, Bitmap.Config.ARGB_8888)
            full.copyPixelsFromBuffer(plane.buffer)
            val safeW = captureWidth.coerceAtMost(full.width)
            if (safeW == full.width) {
                full
            } else {
                val cropped = Bitmap.createBitmap(full, 0, 0, safeW, captureHeight)
                full.recycle()
                cropped
            }
        } catch (_: Exception) { null } finally { image.close() }

        restoreOverlayVisibility()
        val recognizer = textRecognizer
        val mlTranslator = translator
        if (bitmap == null || recognizer == null || mlTranslator == null) {
            bitmap?.recycle(); finishScan(); return
        }

        val barLoc = IntArray(2)
        controlBarView?.getLocationOnScreen(barLoc)
        val barRect = Rect(barLoc[0], barLoc[1], barLoc[0] + (controlBarView?.width ?: 0), barLoc[1] + (controlBarView?.height ?: 0))
        val scaleX = screenWidth.toFloat() / bitmap.width.toFloat()
        val scaleY = screenHeight.toFloat() / bitmap.height.toFloat()

        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { visionText ->
                val detected = mutableListOf<DetectedBlock>()
                val pattern = Regex("[A-Za-z]{2,}")
                for (block in visionText.textBlocks) {
                    val box = block.boundingBox ?: continue
                    val raw = block.text.replace("\n", " ").trim()
                    if (!pattern.containsMatchIn(raw)) continue
                    val rect = RectF(box.left * scaleX, box.top * scaleY, box.right * scaleX, box.bottom * scaleY)
                    if (barRect.contains(rect.centerX().toInt(), rect.centerY().toInt())) continue
                    val (bg, fg) = resolveBlockColors(bitmap, box)
                    detected.add(DetectedBlock(rect, raw, block.lines.size.coerceAtLeast(1), bg, fg))
                }
                bitmap.recycle()
                if (detected.isEmpty()) {
                    mainHandler.post { overlayView?.clearBlocks() }
                    finishScan()
                } else {
                    translateDetectedBlocks(mlTranslator, detected)
                }
            }
            .addOnFailureListener { bitmap.recycle(); finishScan() }
    }

    private fun translateDetectedBlocks(mlTranslator: Translator, detected: List<DetectedBlock>) {
        val results = arrayOfNulls<TranslatedBlock>(detected.size)
        val remaining = AtomicInteger(detected.size)
        detected.forEachIndexed { idx, item ->
            mlTranslator.translate(item.englishText)
                .addOnSuccessListener { th ->
                    if (th.isNotBlank()) {
                        results[idx] = TranslatedBlock(item.screenRect, th.trim(), item.lineCount, item.bgColor, item.textColor)
                    }
                }
                .addOnCompleteListener {
                    if (remaining.decrementAndGet() == 0) {
                        val finalBlocks = results.filterNotNull()
                        mainHandler.post {
                            overlayView?.updateBlocks(finalBlocks)
                        }
                        finishScan()
                    }
                }
        }
    }

    private fun resolveBlockColors(bitmap: Bitmap, box: Rect): Pair<Int, Int> {
        val alpha = (bgOpacity * 255f).roundToInt().coerceIn(0, 255)
        if (bgStyle == "dark") {
            return Color.argb(alpha, 15, 23, 42) to Color.WHITE
        }
        if (bgStyle == "light") {
            return Color.argb(alpha, 248, 250, 252) to Color.parseColor("#0F172A")
        }
        if (bitmap.width <= 0 || bitmap.height <= 0) {
            return Color.argb(alpha, 15, 23, 42) to Color.WHITE
        }
        return try {
            val left = (box.left - 2).coerceIn(0, bitmap.width - 1)
            val right = (box.right + 2).coerceIn(0, bitmap.width - 1)
            val top = (box.top - 2).coerceIn(0, bitmap.height - 1)
            val bottom = (box.bottom + 2).coerceIn(0, bitmap.height - 1)
            val points = listOf(
                left to top,
                right to top,
                left to bottom,
                right to bottom,
                ((left + right) / 2) to top,
                ((left + right) / 2) to bottom
            )
            var rSum = 0
            var gSum = 0
            var bSum = 0
            for ((px, py) in points) {
                val pixel = bitmap.getPixel(px, py)
                rSum += Color.red(pixel)
                gSum += Color.green(pixel)
                bSum += Color.blue(pixel)
            }
            val count = points.size
            val r = rSum / count
            val g = gSum / count
            val b = bSum / count
            val luminance = 0.299 * r + 0.587 * g + 0.114 * b
            val bg = Color.argb(alpha, r, g, b)
            val fg = if (luminance > 140.0) Color.parseColor("#0F172A") else Color.WHITE
            bg to fg
        } catch (_: Exception) {
            Color.argb(alpha, 15, 23, 42) to Color.WHITE
        }
    }

    private fun restoreOverlayVisibility() {
        mainHandler.post { overlayView?.visibility = View.VISIBLE }
    }

    private fun finishScan() {
        isScanning.set(false)
        updateActionButtonLabel(false)
    }

    private fun releaseCaptureResources() {
        try { virtualDisplay?.release() } catch (_: Exception) {}
        virtualDisplay = null
        try { imageReader?.close() } catch (_: Exception) {}
        imageReader = null
        try { mediaProjection?.stop() } catch (_: Exception) {}
        mediaProjection = null
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        releaseCaptureResources()
        overlayView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        overlayView = null
        controlBarView?.let { try { windowManager.removeView(it) } catch (_: Exception) {} }
        controlBarView = null
        actionButton = null
        try { textRecognizer?.close() } catch (_: Exception) {}
        textRecognizer = null
        try { translator?.close() } catch (_: Exception) {}
        translator = null
        try { captureThread?.quitSafely() } catch (_: Exception) {}
        captureThread = null
        captureHandler = null
        super.onDestroy()
    }

    private fun toast(message: String) {
        mainHandler.post { Toast.makeText(this, message, Toast.LENGTH_SHORT).show() }
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).roundToInt()
    }

    private inner class InPlaceOverlayView(context: Context) : View(context) {
        private val blocks = mutableListOf<TranslatedBlock>()
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        private val drawRect = RectF()

        var fontScaleFactor: Float = 1.0f
            set(value) {
                field = value
                invalidate()
            }

        fun updateBlocks(newBlocks: List<TranslatedBlock>) {
            blocks.clear()
            blocks.addAll(newBlocks)
            invalidate()
        }

        fun clearBlocks() {
            if (blocks.isEmpty()) return
            blocks.clear()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (blocks.isEmpty()) return

            val pad = dp(4).toFloat()
            val radius = dp(6).toFloat()
            val minTextPx = dp(9).toFloat()
            val maxTextPx = dp(26).toFloat()

            for (block in blocks) {
                drawRect.set(
                    (block.screenRect.left - pad).coerceAtLeast(0f),
                    (block.screenRect.top - pad).coerceAtLeast(0f),
                    (block.screenRect.right + pad).coerceAtMost(width.toFloat()),
                    (block.screenRect.bottom + pad).coerceAtMost(height.toFloat())
                )
                val availW = (drawRect.width() - pad * 2f).toInt().coerceAtLeast(1)
                val availH = (drawRect.height() - pad * 2f).coerceAtLeast(1f)

                bgPaint.color = block.bgColor
                canvas.drawRoundRect(drawRect, radius, radius, bgPaint)

                textPaint.color = block.textColor
                var sizePx = ((block.screenRect.height() / block.lineCount.coerceAtLeast(1)) * 0.72f * fontScaleFactor)
                    .coerceIn(minTextPx, maxTextPx)
                textPaint.textSize = sizePx

                var layout = buildStaticLayout(block.thaiText, textPaint, availW)
                while (layout.height > availH && sizePx > minTextPx) {
                    sizePx = (sizePx - dp(1).toFloat()).coerceAtLeast(minTextPx)
                    textPaint.textSize = sizePx
                    layout = buildStaticLayout(block.thaiText, textPaint, availW)
                }

                canvas.save()
                canvas.clipRect(drawRect)
                val offsetY = drawRect.top + pad + ((availH - layout.height).coerceAtLeast(0f) / 2f)
                canvas.translate(drawRect.left + pad, offsetY)
                layout.draw(canvas)
                canvas.restore()
            }
        }

        private fun buildStaticLayout(text: String, paint: TextPaint, width: Int): StaticLayout {
            val safeWidth = width.coerceAtLeast(1)
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                StaticLayout.Builder.obtain(text, 0, text.length, paint, safeWidth)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(0f, 1.05f)
                    .setIncludePad(false)
                    .build()
            } else {
                @Suppress("DEPRECATION")
                StaticLayout(text, paint, safeWidth, Layout.Alignment.ALIGN_NORMAL, 1.05f, 0f, false)
            }
        }
    }
}
