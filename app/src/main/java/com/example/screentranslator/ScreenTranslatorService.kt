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
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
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
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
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
        private const val GRID_SIZE = 24
        private const val MIN_CLEAN_CAPTURE_GAP_MS = 220L

        @Volatile
        var isRunning: Boolean = false

        private val ENGLISH_ANY_REGEX = Regex("[A-Za-z]")
        private val ENGLISH_WORD_REGEX = Regex("[A-Za-z]+")
        private val MULTI_SPACE_REGEX = Regex("\\s{2,}")
        private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([.,!?:;])")

        // แปลวลี/สำนวนสั้นที่พบบ่อยในเกม มังงะ และแอป ให้เป็นภาษาไทยธรรมชาติทันที
        private val EXACT_PHRASE_THAI = mapOf(
            "no way" to "ไม่มีทางเลย",
            "hold on" to "เดี๋ยวก่อน",
            "hang on" to "รอแป๊บนะ",
            "wait a sec" to "รอแป๊บหนึ่ง",
            "wait a second" to "รอสักครู่",
            "never mind" to "ช่างเถอะ",
            "nevermind" to "ช่างเถอะ",
            "come on" to "เอาหน่า",
            "watch out" to "ระวัง!",
            "look out" to "ระวัง!",
            "calm down" to "ใจเย็นๆ",
            "give up" to "ยอมแพ้",
            "cheer up" to "สู้ๆ นะ",
            "take care" to "ดูแลตัวเองนะ",
            "my bad" to "โทษที พลาดเอง",
            "no worries" to "ไม่เป็นไรเลย",
            "no problem" to "ไม่มีปัญหา",
            "up to you" to "แล้วแต่เลย",
            "make sense" to "ฟังดูมีเหตุผล",
            "makes sense" to "ฟังดูมีเหตุผล",
            "are you kidding me" to "ล้อเล่นใช่ไหมเนี่ย",
            "you kidding me" to "ล้อเล่นใช่ไหมเนี่ย",
            "what the hell" to "อะไรกันเนี่ย",
            "what the heck" to "อะไรกันเนี่ย",
            "piece of cake" to "ง่ายนิดเดียว",
            "let's go" to "ลุยเลย!",
            "lets go" to "ลุยเลย!",
            "good luck" to "ขอให้โชคดี",
            "game over" to "จบเกม",
            "level up" to "เลเวลอัป!",
            "critical hit" to "โจมตีติดคริ!",
            "out of stock" to "สินค้าหมด",
            "sold out" to "ขายหมดแล้ว",
            "try again" to "ลองใหม่อีกครั้ง",
            "check it out" to "ลองดูสิ",
            "so far so good" to "ตอนนี้ยังไปได้ดี",
            "fair enough" to "ก็สมเหตุสมผลดี",
            "just in case" to "เผื่อเอาไว้ก่อน",
            "for real" to "เอาจริงดิ",
            "by the way" to "ว่าแต่...",
            "see ya" to "ไว้เจอกันนะ",
            "see you" to "ไว้เจอกันนะ",
            "got it" to "เข้าใจแล้ว",
            "gotcha" to "เข้าใจแล้ว",
            "sign in" to "เข้าสู่ระบบ",
            "log in" to "เข้าสู่ระบบ",
            "sign out" to "ออกจากระบบ",
            "log out" to "ออกจากระบบ",
            "sign up" to "สมัครสมาชิก",
            "tap to continue" to "แตะเพื่อดำเนินการต่อ",
            "click to continue" to "กดเพื่อดำเนินการต่อ",
            "press any key" to "กดปุ่มใดก็ได้",
            "not enough" to "ไม่เพียงพอ",
            "insufficient funds" to "ยอดเงินไม่พอ",
            "connection lost" to "การเชื่อมต่อขาดหาย",
            "network error" to "เครือข่ายมีปัญหา",
            "are you sure" to "แน่ใจไหม?",
            "of course" to "แน่นอนอยู่แล้ว",
            "shut up" to "หุบปากไปเลย",
            "leave me alone" to "ปล่อยฉันอยู่คนเดียว",
            "i don't care" to "ฉันไม่สน",
            "i dont care" to "ฉันไม่สน",
            "who cares" to "ใครจะไปสน"
        )

        // แปลงสำนวน คำย่อ และคำสแลงในประโยคยาวให้เป็นภาษาอังกฤษเข้าใจง่ายก่อนส่งแปล
        private val IDIOM_SIMPLIFY_RULES: List<Pair<Regex, String>> = listOf(
            Regex("\\bgonna\\b", RegexOption.IGNORE_CASE) to "going to",
            Regex("\\bwanna\\b", RegexOption.IGNORE_CASE) to "want to",
            Regex("\\bgotta\\b", RegexOption.IGNORE_CASE) to "have to",
            Regex("\\bdunno\\b", RegexOption.IGNORE_CASE) to "do not know",
            Regex("\\blemme\\b", RegexOption.IGNORE_CASE) to "let me",
            Regex("\\bgimme\\b", RegexOption.IGNORE_CASE) to "give me",
            Regex("\\bkinda\\b", RegexOption.IGNORE_CASE) to "somewhat",
            Regex("\\bsorta\\b", RegexOption.IGNORE_CASE) to "somewhat",
            Regex("\\bain't\\b", RegexOption.IGNORE_CASE) to "is not",
            Regex("\\by'all\\b", RegexOption.IGNORE_CASE) to "you all",
            Regex("\\bidk\\b", RegexOption.IGNORE_CASE) to "I do not know",
            Regex("\\btbh\\b", RegexOption.IGNORE_CASE) to "to be honest",
            Regex("\\bimo\\b", RegexOption.IGNORE_CASE) to "in my opinion",
            Regex("\\bbtw\\b", RegexOption.IGNORE_CASE) to "by the way",
            Regex("\\basap\\b", RegexOption.IGNORE_CASE) to "as soon as possible",
            Regex("\\bfyi\\b", RegexOption.IGNORE_CASE) to "for your information",
            Regex("\\bbrb\\b", RegexOption.IGNORE_CASE) to "be right back",
            Regex("\\bpiece of cake\\b", RegexOption.IGNORE_CASE) to "very easy",
            Regex("\\bbreak a leg\\b", RegexOption.IGNORE_CASE) to "good luck",
            Regex("\\bout of the blue\\b", RegexOption.IGNORE_CASE) to "suddenly",
            Regex("\\bonce in a blue moon\\b", RegexOption.IGNORE_CASE) to "very rarely",
            Regex("\\bunder the weather\\b", RegexOption.IGNORE_CASE) to "feeling sick",
            Regex("\\bcall it a day\\b", RegexOption.IGNORE_CASE) to "stop working for today",
            Regex("\\bcost an arm and a leg\\b", RegexOption.IGNORE_CASE) to "very expensive",
            Regex("\\bspill the beans\\b", RegexOption.IGNORE_CASE) to "tell the secret",
            Regex("\\bbite the bullet\\b", RegexOption.IGNORE_CASE) to "accept the hard situation",
            Regex("\\bget out of hand\\b", RegexOption.IGNORE_CASE) to "get out of control",
            Regex("\\bon the same page\\b", RegexOption.IGNORE_CASE) to "understanding the same thing",
            Regex("\\bhang in there\\b", RegexOption.IGNORE_CASE) to "do not give up",
            Regex("\\blong story short\\b", RegexOption.IGNORE_CASE) to "in short",
            Regex("\\bin a nutshell\\b", RegexOption.IGNORE_CASE) to "in summary",
            Regex("\\bat the end of the day\\b", RegexOption.IGNORE_CASE) to "ultimately",
            Regex("\\bfigure out\\b", RegexOption.IGNORE_CASE) to "understand and solve",
            Regex("\\bfigured out\\b", RegexOption.IGNORE_CASE) to "understood and solved",
            Regex("\\bfiguring out\\b", RegexOption.IGNORE_CASE) to "trying to understand",
            Regex("\\bmake sense\\b", RegexOption.IGNORE_CASE) to "be reasonable",
            Regex("\\bmakes sense\\b", RegexOption.IGNORE_CASE) to "is reasonable",
            Regex("\\bmade sense\\b", RegexOption.IGNORE_CASE) to "was reasonable",
            Regex("\\bhold on\\b", RegexOption.IGNORE_CASE) to "wait a moment",
            Regex("\\bhang on\\b", RegexOption.IGNORE_CASE) to "wait a moment",
            Regex("\\bwatch out\\b", RegexOption.IGNORE_CASE) to "be careful",
            Regex("\\blook out\\b", RegexOption.IGNORE_CASE) to "be careful",
            Regex("\\bgive up\\b", RegexOption.IGNORE_CASE) to "quit trying",
            Regex("\\bgave up\\b", RegexOption.IGNORE_CASE) to "quit trying",
            Regex("\\brun out of\\b", RegexOption.IGNORE_CASE) to "have no more",
            Regex("\\bran out of\\b", RegexOption.IGNORE_CASE) to "had no more",
            Regex("\\bend up\\b", RegexOption.IGNORE_CASE) to "finally become",
            Regex("\\bended up\\b", RegexOption.IGNORE_CASE) to "finally became",
            Regex("\\bfreak out\\b", RegexOption.IGNORE_CASE) to "panic",
            Regex("\\bfreaking out\\b", RegexOption.IGNORE_CASE) to "panicking",
            Regex("\\bcalm down\\b", RegexOption.IGNORE_CASE) to "relax",
            Regex("\\bwhat the hell\\b", RegexOption.IGNORE_CASE) to "what is happening",
            Regex("\\bwhat the heck\\b", RegexOption.IGNORE_CASE) to "what is happening",
            Regex("\\bno wonder\\b", RegexOption.IGNORE_CASE) to "it is not surprising",
            Regex("\\bnever mind\\b", RegexOption.IGNORE_CASE) to "forget about it",
            Regex("\\btake it easy\\b", RegexOption.IGNORE_CASE) to "relax",
            Regex("\\bscrew up\\b", RegexOption.IGNORE_CASE) to "make a big mistake",
            Regex("\\bscrewed up\\b", RegexOption.IGNORE_CASE) to "made a big mistake",
            Regex("\\bmess up\\b", RegexOption.IGNORE_CASE) to "make a mistake",
            Regex("\\bmessed up\\b", RegexOption.IGNORE_CASE) to "made a mistake",
            Regex("\\bshow off\\b", RegexOption.IGNORE_CASE) to "boast",
            Regex("\\bpass away\\b", RegexOption.IGNORE_CASE) to "die",
            Regex("\\bpassed away\\b", RegexOption.IGNORE_CASE) to "died",
            Regex("\\bback off\\b", RegexOption.IGNORE_CASE) to "step back"
        )

        // เกลาคำแปลไทยที่ ML Kit มักแปลตรงตัวเกินไปให้เป็นภาษาพูดคนไทย
        private val THAI_POLISH_RULES: List<Pair<String, String>> = listOf(
            "ชิ้นส่วนของเค้ก" to "ง่ายนิดเดียว",
            "ทำลายขา" to "ขอให้โชคดี",
            "อยู่ใต้สภาพอากาศ" to "ไม่ค่อยสบาย",
            "หกถั่ว" to "หลุดปากบอกความลับ",
            "กัดกระสุน" to "กัดฟันสู้",
            "อยู่นอกมือ" to "เกินควบคุม",
            "เรียกมันว่าวัน" to "พอแค่นี้สำหรับวันนี้",
            "คุณกำลังล้อเล่นฉัน" to "ล้อเล่นใช่ไหมเนี่ย",
            "ล้อเล่นกับฉัน" to "ล้อเล่นใช่ไหม",
            "ไม่มีเหงื่อ" to "สบายมาก",
            "มันทำให้รู้สึก" to "มันสมเหตุสมผล",
            "ทำให้รู้สึก" to "สมเหตุสมผล",
            "นรกอะไร" to "อะไรกันเนี่ย",
            "อะไรในโลก" to "อะไรกันเนี่ย",
            "ไม่เป็นไรเกี่ยวกับมัน" to "ช่างมันเถอะ"
        )

        // พจนานุกรมสำรองสำหรับคำเดี่ยว คำเกม คำแอป และคำศัพท์เฉพาะ
        private val COMMON_WORD_FALLBACK = mapOf(
            "ok" to "ตกลง",
            "yes" to "ใช่",
            "no" to "ไม่",
            "on" to "เปิด",
            "off" to "ปิด",
            "go" to "ไป",
            "hp" to "พลังชีวิต",
            "mp" to "มานา",
            "sp" to "ค่าพลัง",
            "lv" to "เลเวล",
            "lvl" to "เลเวล",
            "exp" to "ค่าประสบการณ์",
            "atk" to "โจมตี",
            "def" to "ป้องกัน",
            "spd" to "ความเร็ว",
            "crit" to "คริติคอล",
            "critical" to "คริติคอล",
            "dmg" to "ดาเมจ",
            "damage" to "ดาเมจ",
            "buff" to "บัฟเพิ่มพลัง",
            "debuff" to "ดีบัฟลดพลัง",
            "nerf" to "ปรับลดพลัง",
            "cooldown" to "คูลดาวน์",
            "stamina" to "ความอึด",
            "stealth" to "ลอบเร้น",
            "craft" to "คราฟต์ของ",
            "loot" to "ของดรอป",
            "spawn" to "จุดเกิด",
            "respawn" to "เกิดใหม่",
            "dungeon" to "ดันเจี้ยน",
            "guild" to "กิลด์",
            "boss" to "บอส",
            "inventory" to "ช่องเก็บของ",
            "achievement" to "ความสำเร็จ",
            "achievements" to "ความสำเร็จ",
            "leaderboard" to "กระดานคะแนน",
            "tutorial" to "สอนเล่น",
            "vs" to "ปะทะ",
            "play" to "เล่น",
            "start" to "เริ่ม",
            "stop" to "หยุด",
            "pause" to "พัก",
            "resume" to "เล่นต่อ",
            "back" to "ย้อนกลับ",
            "next" to "ถัดไป",
            "skip" to "ข้าม",
            "menu" to "เมนู",
            "home" to "หน้าหลัก",
            "exit" to "ออก",
            "quit" to "ออก",
            "save" to "บันทึก",
            "load" to "โหลด",
            "shop" to "ร้านค้า",
            "store" to "ร้านค้า",
            "item" to "ไอเทม",
            "items" to "ไอเทม",
            "bag" to "กระเป๋า",
            "skill" to "สกิล",
            "skills" to "สกิล",
            "quest" to "ภารกิจ",
            "quests" to "ภารกิจ",
            "map" to "แผนที่",
            "cancel" to "ยกเลิก",
            "confirm" to "ยืนยัน",
            "submit" to "ส่งข้อมูล",
            "apply" to "นำไปใช้",
            "reset" to "รีเซ็ต",
            "restore" to "กู้คืน",
            "backup" to "สำรองข้อมูล",
            "sync" to "ซิงค์ข้อมูล",
            "close" to "ปิด",
            "open" to "เปิด",
            "retry" to "ลองใหม่",
            "settings" to "การตั้งค่า",
            "setting" to "ตั้งค่า",
            "options" to "ตัวเลือก",
            "option" to "ตัวเลือก",
            "default" to "ค่าเริ่มต้น",
            "customize" to "ปรับแต่ง",
            "performance" to "ประสิทธิภาพ",
            "resolution" to "ความละเอียด",
            "graphics" to "กราฟิก",
            "sensitivity" to "ความไว",
            "language" to "ภาษา",
            "audio" to "เสียง",
            "subtitle" to "คำบรรยาย",
            "subtitles" to "คำบรรยาย",
            "brightness" to "ความสว่าง",
            "notification" to "การแจ้งเตือน",
            "notifications" to "การแจ้งเตือน",
            "privacy" to "ความเป็นส่วนตัว",
            "permission" to "การอนุญาต",
            "permissions" to "การอนุญาต",
            "subscription" to "การสมัครสมาชิก",
            "account" to "บัญชี",
            "profile" to "โปรไฟล์",
            "network" to "เครือข่าย",
            "connection" to "การเชื่อมต่อ",
            "download" to "ดาวน์โหลด",
            "update" to "อัปเดต",
            "install" to "ติดตั้ง",
            "uninstall" to "ถอนการติดตั้ง",
            "storage" to "พื้นที่จัดเก็บ",
            "memory" to "หน่วยความจำ",
            "battery" to "แบตเตอรี่",
            "help" to "ช่วยเหลือ",
            "info" to "ข้อมูล",
            "new" to "ใหม่",
            "free" to "ฟรี",
            "buy" to "ซื้อ",
            "sell" to "ขาย",
            "use" to "ใช้",
            "equip" to "สวมใส่",
            "upgrade" to "อัปเกรด",
            "level" to "เลเวล",
            "score" to "คะแนน",
            "win" to "ชนะ",
            "lose" to "แพ้",
            "loading" to "กำลังโหลด",
            "continue" to "ดำเนินการต่อ",
            "login" to "เข้าสู่ระบบ",
            "logout" to "ออกจากระบบ",
            "search" to "ค้นหา",
            "share" to "แชร์",
            "edit" to "แก้ไข",
            "delete" to "ลบ",
            "done" to "เสร็จสิ้น",
            "more" to "เพิ่มเติม",
            "all" to "ทั้งหมด",
            "i" to "ฉัน",
            "a" to "หนึ่ง"
        )
    }

    private data class GroupedText(
        val box: Rect,
        val text: String,
        val lineCount: Int
    )

    private data class DetectedBlock(
        val bitmapBox: Rect,
        val screenRect: RectF,
        val englishText: String,
        val lineCount: Int,
        val bgColor: Int,
        val textColor: Int
    )

    private data class TranslatedBlock(
        val bitmapBox: Rect,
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
    private var captureWidth = 648
    private var captureHeight = 1440

    private var mode = "tap"
    private var bgStyle = "auto"
    private var bgOpacity = 0.95f
    private var fontScale = 1.0f
    private var autoIntervalMs = 500L

    private var isAutoPaused = false
    private var isModelReady = false
    private val isScanning = AtomicBoolean(false)

    @Volatile
    private var hasActiveOverlayBlocks = false

    @Volatile
    private var lastCleanSignature: IntArray? = null

    @Volatile
    private var lastOverlayBitmapRects: List<Rect> = emptyList()

    @Volatile
    private var controlBarScreenRect = Rect()

    @Volatile
    private var lastCleanCaptureElapsedMs = 0L

    @Volatile
    private var consecutiveEmptyFrames = 0

    private val translationCache = ConcurrentHashMap<String, String>()

    private val autoScanRunnable = object : Runnable {
        override fun run() {
            if (!isRunning || mode != "auto" || isAutoPaused) return
            if (!isModelReady) {
                scheduleNextAutoScan(500L)
                return
            }
            if (isScanning.get()) {
                scheduleNextAutoScan(autoIntervalMs)
                return
            }
            triggerFullScreenTranslation(forceRefresh = false)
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
        clearOverlayState()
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
            autoIntervalMs = json.optLong("intervalMs", autoIntervalMs).coerceIn(100L, 5000L)
            overlayView?.fontScaleFactor = fontScale
            refreshModeSchedule()
        } catch (_: Exception) {}
    }

    private fun scheduleNextAutoScan(delayMs: Long) {
        mainHandler.removeCallbacks(autoScanRunnable)
        if (isRunning && mode == "auto" && !isAutoPaused) {
            mainHandler.postDelayed(autoScanRunnable, delayMs.coerceAtLeast(100L))
        }
    }

    private fun refreshModeSchedule() {
        mainHandler.removeCallbacks(autoScanRunnable)
        updateActionButtonLabel(false)
        if (isRunning && mode == "auto" && !isAutoPaused) {
            scheduleNextAutoScan(min(autoIntervalMs, 300L))
        }
    }

    private fun updateActionButtonLabel(busy: Boolean) {
        mainHandler.post {
            actionButton?.text = when {
                busy && mode != "auto" -> "..."
                mode == "auto" -> if (isAutoPaused) "พัก" else "ออโต้"
                else -> "แปล"
            }
        }
    }

    private fun setupFullScreenOverlay() {
        if (overlayView != null) return
        val view = InPlaceOverlayView(this).apply {
            fontScaleFactor = fontScale
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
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
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        overlayView = view
        windowManager.addView(view, params)
    }

    private fun updateControlBarScreenRect() {
        val bar = controlBarView ?: return
        val loc = IntArray(2)
        bar.getLocationOnScreen(loc)
        controlBarScreenRect = Rect(loc[0], loc[1], loc[0] + bar.width, loc[1] + bar.height)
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
        var sx = 0
        var sy = 0
        var tx = 0f
        var ty = 0f
        dragHandle.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    sx = params.x
                    sy = params.y
                    tx = e.rawX
                    ty = e.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = sx + (e.rawX - tx).roundToInt()
                    params.y = sy + (e.rawY - ty).roundToInt()
                    try {
                        windowManager.updateViewLayout(container, params)
                    } catch (_: Exception) {}
                    updateControlBarScreenRect()
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    updateControlBarScreenRect()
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
                if (!isModelReady) {
                    toast("กำลังโหลดชุดภาษาไทย กรุณารอสักครู่...")
                    return@setOnClickListener
                }
                if (mode == "auto") {
                    isAutoPaused = !isAutoPaused
                    if (isAutoPaused) clearOverlayState()
                    refreshModeSchedule()
                } else {
                    triggerFullScreenTranslation(forceRefresh = true)
                }
            }
            setOnLongClickListener {
                if (isModelReady) {
                    triggerFullScreenTranslation(forceRefresh = true)
                }
                true
            }
        }

        val clearBtn = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setOnClickListener { clearOverlayState() }
            setOnLongClickListener {
                toast("ปิดตัวแปลภาษาแล้ว")
                stopSelf()
                true
            }
        }

        container.addView(dragHandle)
        container.addView(translateBtn)
        container.addView(clearBtn)
        actionButton = translateBtn
        controlBarView = container
        windowManager.addView(container, params)
        container.post { updateControlBarScreenRect() }
    }

    private fun clearOverlayState() {
        hasActiveOverlayBlocks = false
        consecutiveEmptyFrames = 0
        lastCleanSignature = null
        lastOverlayBitmapRects = emptyList()
        mainHandler.post {
            overlayView?.alpha = 1f
            overlayView?.visibility = View.VISIBLE
            overlayView?.clearBlocks()
        }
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
        val scale = min(1f, 1440f / max(screenWidth, screenHeight))
        return (((screenWidth * scale).toInt() / 2) * 2).coerceAtLeast(2) to
            (((screenHeight * scale).toInt() / 2) * 2).coerceAtLeast(2)
    }

    private fun startScreenCapture(resultCode: Int, data: Intent) {
        releaseCaptureResources()
        val mpManager = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = mpManager.getMediaProjection(resultCode, data)?.apply {
            registerCallback(object : MediaProjection.Callback() {
                override fun onStop() {
                    mainHandler.post { stopSelf() }
                }
            }, mainHandler)
        }
        val (w, h) = computeCaptureDimensions()
        captureWidth = w
        captureHeight = h
        imageReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "ScreenTranslatorV2Display",
            w,
            h,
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
            val newReader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 3)
            imageReader = newReader
            virtualDisplay?.resize(w, h, resources.displayMetrics.densityDpi)
            virtualDisplay?.surface = newReader.surface
            oldReader?.close()
        } catch (_: Exception) {}
    }

    private fun triggerFullScreenTranslation(forceRefresh: Boolean) {
        if (!isRunning) return
        if (!isScanning.compareAndSet(false, true)) return
        val handler = captureHandler
        if (handler == null) {
            finishScan()
            return
        }

        if (forceRefresh) {
            updateActionButtonLabel(true)
            beginCleanCapture(forceRefresh = true)
            return
        }

        // โหมดออโต้: ตรวจจับความเปลี่ยนแปลงก่อนโดยไม่ซ่อนคำแปล (นิ่งสนิท ไม่กระพริบ)
        if (hasActiveOverlayBlocks) {
            handler.post {
                val probeImage = try {
                    imageReader?.acquireLatestImage()
                } catch (_: Exception) {
                    null
                }
                if (probeImage == null) {
                    finishScan()
                    return@post
                }
                val probeSig = extractSignatureFromImage(probeImage)
                try { probeImage.close() } catch (_: Exception) {}
                val prevSig = lastCleanSignature
                if (probeSig != null && prevSig != null && !isScreenChanged(probeSig, prevSig)) {
                    finishScan()
                    return@post
                }
                val now = SystemClock.elapsedRealtime()
                if (now - lastCleanCaptureElapsedMs < MIN_CLEAN_CAPTURE_GAP_MS) {
                    finishScan()
                    return@post
                }
                beginCleanCapture(forceRefresh = false)
            }
        } else {
            beginCleanCapture(forceRefresh = false)
        }
    }

    private fun beginCleanCapture(forceRefresh: Boolean) {
        val handler = captureHandler
        if (handler == null) {
            finishScan()
            return
        }
        lastCleanCaptureElapsedMs = SystemClock.elapsedRealtime()
        val needHide = hasActiveOverlayBlocks
        if (needHide) {
            handler.post {
                try {
                    imageReader?.acquireLatestImage()?.close()
                } catch (_: Exception) {}
                mainHandler.post {
                    overlayView?.alpha = 0f
                    handler.postDelayed(
                        { grabFrameAndProcess(retriesLeft = 4, wasHidden = true, forceRefresh = forceRefresh) },
                        28L
                    )
                }
            }
        } else {
            handler.post {
                grabFrameAndProcess(retriesLeft = 3, wasHidden = false, forceRefresh = forceRefresh)
            }
        }
    }

    private fun grabFrameAndProcess(retriesLeft: Int, wasHidden: Boolean, forceRefresh: Boolean) {
        if (!isRunning) {
            if (wasHidden) restoreOverlayVisibility()
            finishScan()
            return
        }

        val image = try {
            imageReader?.acquireLatestImage()
        } catch (_: Exception) {
            null
        }

        if (image == null) {
            if (retriesLeft > 0) {
                if (!wasHidden && retriesLeft == 3) {
                    mainHandler.post {
                        val bar = controlBarView
                        if (bar != null) {
                            bar.alpha = if (bar.alpha >= 1f) 0.996f else 1f
                        }
                    }
                }
                val delayMs = if (wasHidden) 18L else 30L
                captureHandler?.postDelayed(
                    { grabFrameAndProcess(retriesLeft - 1, wasHidden, forceRefresh) },
                    delayMs
                )
            } else {
                if (wasHidden) restoreOverlayVisibility()
                finishScan()
            }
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
        } catch (_: Exception) {
            null
        } finally {
            try { image.close() } catch (_: Exception) {}
        }

        // คืนความชัดเจนของคำแปลทันทีหลังจับภาพเสร็จ (ลดจังหวะกระพริบให้สั้นที่สุด)
        if (wasHidden) {
            restoreOverlayVisibility()
        }

        val recognizer = textRecognizer
        val mlTranslator = translator
        if (bitmap == null || recognizer == null || mlTranslator == null) {
            safeRecycle(bitmap)
            finishScan()
            return
        }

        val cleanSignature = extractSignatureFromBitmap(bitmap)
        val scaleX = screenWidth.toFloat() / bitmap.width.toFloat()
        val scaleY = screenHeight.toFloat() / bitmap.height.toFloat()
        val barRect = controlBarScreenRect

        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { visionText ->
                val detected = mutableListOf<DetectedBlock>()
                for (block in visionText.textBlocks) {
                    val groups = extractSmartGroups(block)
                    for (group in groups) {
                        if (!ENGLISH_ANY_REGEX.containsMatchIn(group.text)) continue
                        val box = group.box
                        val rect = RectF(
                            box.left * scaleX,
                            box.top * scaleY,
                            box.right * scaleX,
                            box.bottom * scaleY
                        )
                        if (barRect.contains(rect.centerX().toInt(), rect.centerY().toInt())) continue
                        val (bg, fg) = resolveBlockColors(bitmap, box)
                        detected.add(
                            DetectedBlock(
                                bitmapBox = Rect(box),
                                screenRect = rect,
                                englishText = group.text,
                                lineCount = group.lineCount,
                                bgColor = bg,
                                textColor = fg
                            )
                        )
                    }
                }
                safeRecycle(bitmap)
                lastCleanSignature = cleanSignature

                if (detected.isEmpty()) {
                    consecutiveEmptyFrames++
                    if (forceRefresh || consecutiveEmptyFrames >= 2) {
                        hasActiveOverlayBlocks = false
                        lastOverlayBitmapRects = emptyList()
                        mainHandler.post { overlayView?.clearBlocks() }
                    }
                    finishScan()
                } else {
                    consecutiveEmptyFrames = 0
                    translateDetectedBlocks(mlTranslator, detected)
                }
            }
            .addOnFailureListener {
                safeRecycle(bitmap)
                finishScan()
            }
            .addOnCanceledListener {
                safeRecycle(bitmap)
                finishScan()
            }
    }

    private fun extractSmartGroups(block: Text.TextBlock): List<GroupedText> {
        val lines = block.lines
        if (lines.isEmpty()) {
            val box = block.boundingBox ?: return emptyList()
            val text = block.text.replace("\n", " ").replace(MULTI_SPACE_REGEX, " ").trim()
            return if (text.isNotEmpty()) listOf(GroupedText(box, text, 1)) else emptyList()
        }

        val sortedLines = lines
            .filter { it.boundingBox != null && it.text.isNotBlank() }
            .sortedWith(compareBy({ it.boundingBox!!.top }, { it.boundingBox!!.left }))
        if (sortedLines.isEmpty()) return emptyList()

        val groups = mutableListOf<MutableList<Text.Line>>()
        for (line in sortedLines) {
            val box = line.boundingBox!!
            val lastGroup = groups.lastOrNull()
            if (lastGroup == null) {
                groups.add(mutableListOf(line))
            } else {
                val prevLine = lastGroup.last()
                val prevBox = prevLine.boundingBox!!
                val prevH = prevBox.height().coerceAtLeast(1)
                val currH = box.height().coerceAtLeast(1)
                val maxH = max(prevH, currH).toFloat()
                val minH = min(prevH, currH).toFloat()
                val vGap = box.top - prevBox.bottom
                val horizontalOverlap = min(prevBox.right, box.right) - max(prevBox.left, box.left)
                val minW = min(prevBox.width(), box.width()).coerceAtLeast(1)

                val similarHeight = (maxH / minH) <= 1.55f
                val closeVertically = vGap >= -minH * 0.3f && vGap <= maxH * 0.75f
                val alignedHorizontally =
                    horizontalOverlap > minW * 0.25f || abs(prevBox.left - box.left) <= maxH * 1.5f
                val prevWords = prevLine.text.trim().split(Regex("\\s+")).size
                val currWords = line.text.trim().split(Regex("\\s+")).size
                val looksLikeParagraph = prevWords >= 2 || currWords >= 2

                if (similarHeight && closeVertically && alignedHorizontally && looksLikeParagraph) {
                    lastGroup.add(line)
                } else {
                    groups.add(mutableListOf(line))
                }
            }
        }

        return groups.map { grp ->
            val union = Rect(grp.first().boundingBox!!)
            for (i in 1 until grp.size) {
                union.union(grp[i].boundingBox!!)
            }
            val joined = grp.joinToString(" ") { it.text.trim() }
                .replace(MULTI_SPACE_REGEX, " ")
                .trim()
            GroupedText(union, joined, grp.size.coerceAtLeast(1))
        }
    }

    private fun translateDetectedBlocks(mlTranslator: Translator, detected: List<DetectedBlock>) {
        val results = arrayOfNulls<TranslatedBlock>(detected.size)
        val remaining = AtomicInteger(detected.size)

        detected.forEachIndexed { idx, item ->
            translateTextRobust(mlTranslator, item.englishText) { translated ->
                if (translated.isNotBlank()) {
                    results[idx] = TranslatedBlock(
                        bitmapBox = item.bitmapBox,
                        screenRect = item.screenRect,
                        thaiText = translated.trim(),
                        lineCount = item.lineCount,
                        bgColor = item.bgColor,
                        textColor = item.textColor
                    )
                }
                if (remaining.decrementAndGet() == 0) {
                    val finalBlocks = results.filterNotNull()
                    val padPx = 12
                    lastOverlayBitmapRects = finalBlocks.map { b ->
                        Rect(
                            (b.bitmapBox.left - padPx).coerceAtLeast(0),
                            (b.bitmapBox.top - padPx).coerceAtLeast(0),
                            (b.bitmapBox.right + padPx).coerceAtMost(captureWidth),
                            (b.bitmapBox.bottom + padPx).coerceAtMost(captureHeight)
                        )
                    }
                    hasActiveOverlayBlocks = finalBlocks.isNotEmpty()
                    mainHandler.post {
                        overlayView?.updateBlocks(finalBlocks)
                    }
                    finishScan()
                }
            }
        }
    }

    private fun translateTextRobust(
        mlTranslator: Translator,
        rawText: String,
        onDone: (String) -> Unit
    ) {
        val trimmed = cleanOcrArtifacts(rawText)
        if (trimmed.isEmpty()) {
            onDone("")
            return
        }

        val cached = translationCache[trimmed]
        if (cached != null) {
            onDone(cached)
            return
        }

        // 1) เช็กวลี/สำนวนที่พบบ่อยก่อน เพื่อแปลเป็นภาษาไทยธรรมชาติทันที
        val normalizedKey = trimmed.lowercase(Locale.US).trimEnd('.', '!', '?', ' ')
        val exactNatural = EXACT_PHRASE_THAI[normalizedKey]
        if (exactNatural != null) {
            putCache(trimmed, exactNatural)
            onDone(exactNatural)
            return
        }

        // 2) เช็กคำเดี่ยวในพจนานุกรมคำศัพท์เกม/แอป
        val directWord = COMMON_WORD_FALLBACK[normalizedKey]
        if (directWord != null) {
            putCache(trimmed, directWord)
            onDone(directWord)
            return
        }

        // 3) แปลงสำนวน คำย่อ และคำสแลงให้เข้าใจง่ายก่อนส่งเข้า ML Kit
        val prepared = simplifyIdiomsAndCase(trimmed)
        mlTranslator.translate(prepared)
            .addOnSuccessListener { firstResult ->
                val cleaned = polishThaiText(firstResult)
                if (cleaned.isNotEmpty() && !ENGLISH_WORD_REGEX.containsMatchIn(cleaned)) {
                    putCache(trimmed, cleaned)
                    onDone(cleaned)
                } else {
                    val base = if (cleaned.isNotEmpty()) cleaned else trimmed
                    translateRemainingEnglishWords(mlTranslator, base) { finalText ->
                        val polished = polishThaiText(finalText)
                        putCache(trimmed, polished)
                        onDone(polished)
                    }
                }
            }
            .addOnFailureListener {
                translateRemainingEnglishWords(mlTranslator, trimmed) { finalText ->
                    onDone(polishThaiText(finalText))
                }
            }
    }

    private fun translateRemainingEnglishWords(
        mlTranslator: Translator,
        text: String,
        onDone: (String) -> Unit
    ) {
        val tokens = ENGLISH_WORD_REGEX.findAll(text)
            .map { it.value }
            .distinct()
            .take(8)
            .toList()
        if (tokens.isEmpty()) {
            onDone(text)
            return
        }

        val replacements = ConcurrentHashMap<String, String>()
        val remaining = AtomicInteger(tokens.size)

        fun finishToken() {
            if (remaining.decrementAndGet() == 0) {
                var updated = text
                for ((orig, th) in replacements) {
                    if (th.isNotBlank() && !th.equals(orig, ignoreCase = true)) {
                        updated = Regex("\\b${Regex.escape(orig)}\\b").replace(updated) { th }
                    }
                }
                onDone(updated)
            }
        }

        for (word in tokens) {
            val lower = word.lowercase(Locale.US)
            val cachedWord = translationCache[lower]
            if (cachedWord != null) {
                replacements[word] = cachedWord
                finishToken()
                continue
            }

            val fallback = COMMON_WORD_FALLBACK[lower]
            if (fallback != null) {
                replacements[word] = fallback
                putCache(lower, fallback)
                finishToken()
                continue
            }

            mlTranslator.translate(lower)
                .addOnSuccessListener { th ->
                    val cleanTh = polishThaiText(th)
                    if (cleanTh.isNotEmpty() && !cleanTh.equals(lower, ignoreCase = true)) {
                        replacements[word] = cleanTh
                        putCache(lower, cleanTh)
                    }
                }
                .addOnCompleteListener {
                    finishToken()
                }
        }
    }

    private fun cleanOcrArtifacts(raw: String): String {
        return raw
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('“', '"')
            .replace('”', '"')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
    }

    private fun simplifyIdiomsAndCase(text: String): String {
        var upper = 0
        var lower = 0
        for (ch in text) {
            if (ch in 'A'..'Z') upper++
            else if (ch in 'a'..'z') lower++
        }
        var processed = if (upper >= 2 && lower == 0) {
            text.lowercase(Locale.US)
        } else {
            text
        }
        for ((pattern, replacement) in IDIOM_SIMPLIFY_RULES) {
            processed = pattern.replace(processed) { replacement }
        }
        return processed
    }

    private fun polishThaiText(text: String): String {
        var result = text.trim()
        if (result.isEmpty()) return ""
        for ((awkward, natural) in THAI_POLISH_RULES) {
            if (result.contains(awkward)) {
                result = result.replace(awkward, natural)
            }
        }
        result = SPACE_BEFORE_PUNCT_REGEX.replace(result, "$1")
        result = MULTI_SPACE_REGEX.replace(result, " ")
        return result.trim()
    }

    private fun putCache(key: String, value: String) {
        if (translationCache.size > 800) {
            translationCache.clear()
        }
        translationCache[key] = value
    }

    private fun extractSignatureFromImage(image: Image): IntArray? {
        return try {
            val plane = image.planes[0]
            val buffer = plane.buffer
            val rowStride = plane.rowStride
            val pixelStride = plane.pixelStride
            val w = captureWidth.coerceAtMost(image.width)
            val h = captureHeight.coerceAtMost(image.height)
            if (w <= 0 || h <= 0) return null
            val sig = IntArray(GRID_SIZE * GRID_SIZE)
            val limit = buffer.limit()
            var idx = 0
            for (gy in 0 until GRID_SIZE) {
                val py = ((gy + 0.5f) * h / GRID_SIZE).toInt().coerceIn(0, h - 1)
                for (gx in 0 until GRID_SIZE) {
                    val px = ((gx + 0.5f) * w / GRID_SIZE).toInt().coerceIn(0, w - 1)
                    val offset = py * rowStride + px * pixelStride
                    if (offset >= 0 && offset + 2 < limit) {
                        val r = buffer.get(offset).toInt() and 0xFF
                        val g = buffer.get(offset + 1).toInt() and 0xFF
                        val b = buffer.get(offset + 2).toInt() and 0xFF
                        sig[idx] = (r * 3 + g * 6 + b) / 10
                    } else {
                        sig[idx] = -1
                    }
                    idx++
                }
            }
            sig
        } catch (_: Exception) {
            null
        }
    }

    private fun extractSignatureFromBitmap(bitmap: Bitmap): IntArray {
        val w = bitmap.width
        val h = bitmap.height
        val sig = IntArray(GRID_SIZE * GRID_SIZE)
        if (w <= 0 || h <= 0) return sig
        var idx = 0
        for (gy in 0 until GRID_SIZE) {
            val py = ((gy + 0.5f) * h / GRID_SIZE).toInt().coerceIn(0, h - 1)
            for (gx in 0 until GRID_SIZE) {
                val px = ((gx + 0.5f) * w / GRID_SIZE).toInt().coerceIn(0, w - 1)
                val pixel = bitmap.getPixel(px, py)
                val r = Color.red(pixel)
                val g = Color.green(pixel)
                val b = Color.blue(pixel)
                sig[idx] = (r * 3 + g * 6 + b) / 10
                idx++
            }
        }
        return sig
    }

    private fun isScreenChanged(probeSig: IntArray, prevSig: IntArray): Boolean {
        val w = captureWidth
        val h = captureHeight
        if (w <= 0 || h <= 0) return true

        val scaleToBmpX = w.toFloat() / screenWidth.toFloat()
        val scaleToBmpY = h.toFloat() / screenHeight.toFloat()
        val barRect = controlBarScreenRect
        val barBmpRect = Rect(
            ((barRect.left * scaleToBmpX) - 12).toInt(),
            ((barRect.top * scaleToBmpY) - 12).toInt(),
            ((barRect.right * scaleToBmpX) + 12).toInt(),
            ((barRect.bottom * scaleToBmpY) + 12).toInt()
        )
        val overlayRects = lastOverlayBitmapRects

        var checked = 0
        var changed = 0
        var idx = 0
        for (gy in 0 until GRID_SIZE) {
            val py = ((gy + 0.5f) * h / GRID_SIZE).toInt().coerceIn(0, h - 1)
            for (gx in 0 until GRID_SIZE) {
                val px = ((gx + 0.5f) * w / GRID_SIZE).toInt().coerceIn(0, w - 1)
                val pVal = probeSig[idx]
                val oVal = prevSig[idx]
                idx++

                if (pVal < 0 || oVal < 0) continue
                if (barBmpRect.contains(px, py)) continue
                var insideOverlay = false
                for (r in overlayRects) {
                    if (r.contains(px, py)) {
                        insideOverlay = true
                        break
                    }
                }
                if (insideOverlay) continue

                checked++
                if (abs(pVal - oVal) > 18) {
                    changed++
                }
            }
        }

        if (checked == 0) return false
        return (changed.toFloat() / checked.toFloat()) >= 0.035f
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
        mainHandler.post {
            overlayView?.alpha = 1f
            overlayView?.visibility = View.VISIBLE
        }
    }

    private fun finishScan() {
        isScanning.set(false)
        updateActionButtonLabel(false)
        if (isRunning && mode == "auto" && !isAutoPaused) {
            scheduleNextAutoScan(autoIntervalMs)
        }
    }

    private fun safeRecycle(bitmap: Bitmap?) {
        try {
            if (bitmap != null && !bitmap.isRecycled) {
                bitmap.recycle()
            }
        } catch (_: Exception) {}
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
        hasActiveOverlayBlocks = false
        consecutiveEmptyFrames = 0
        lastCleanSignature = null
        lastOverlayBitmapRects = emptyList()
        translationCache.clear()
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
                if (field != value) {
                    field = value
                    invalidate()
                }
            }

        fun updateBlocks(newBlocks: List<TranslatedBlock>) {
            val stabilized = stabilizeBlocks(blocks, newBlocks)
            if (isSameBlocks(blocks, stabilized)) return
            blocks.clear()
            blocks.addAll(stabilized)
            invalidate()
        }

        fun clearBlocks() {
            if (blocks.isEmpty()) return
            blocks.clear()
            invalidate()
        }

        // ล็อกตำแหน่งเดิมหากข้อความเหมือนเดิมและกล่องขยับเพียงเล็กน้อย ป้องกันตัวหนังสือสั่น
        private fun stabilizeBlocks(
            oldList: List<TranslatedBlock>,
            newList: List<TranslatedBlock>
        ): List<TranslatedBlock> {
            if (oldList.isEmpty()) return newList
            val tolerance = dp(12).toFloat()
            return newList.map { curr ->
                val match = oldList.firstOrNull { prev ->
                    prev.thaiText == curr.thaiText &&
                        abs(prev.screenRect.left - curr.screenRect.left) <= tolerance &&
                        abs(prev.screenRect.top - curr.screenRect.top) <= tolerance &&
                        abs(prev.screenRect.right - curr.screenRect.right) <= tolerance &&
                        abs(prev.screenRect.bottom - curr.screenRect.bottom) <= tolerance
                }
                if (match != null) {
                    curr.copy(screenRect = RectF(match.screenRect), bgColor = match.bgColor, textColor = match.textColor)
                } else {
                    curr
                }
            }
        }

        private fun isSameBlocks(a: List<TranslatedBlock>, b: List<TranslatedBlock>): Boolean {
            if (a.size != b.size) return false
            for (i in a.indices) {
                val x = a[i]
                val y = b[i]
                if (x.thaiText != y.thaiText) return false
                if (abs(x.screenRect.left - y.screenRect.left) > 4f ||
                    abs(x.screenRect.top - y.screenRect.top) > 4f ||
                    abs(x.screenRect.right - y.screenRect.right) > 4f ||
                    abs(x.screenRect.bottom - y.screenRect.bottom) > 4f
                ) {
                    return false
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (blocks.isEmpty()) return

            val pad = dp(4).toFloat()
            val radius = dp(6).toFloat()
            val minTextPx = dp(9).toFloat()
            val maxTextPx = dp(26).toFloat()

            for (block in blocks) {
                var left = (block.screenRect.left - pad).coerceAtLeast(0f)
                var right = (block.screenRect.right + pad).coerceAtMost(width.toFloat())
                val top = (block.screenRect.top - pad).coerceAtLeast(0f)
                val bottom = (block.screenRect.bottom + pad).coerceAtMost(height.toFloat())

                textPaint.color = block.textColor
                var sizePx =
                    ((block.screenRect.height() / block.lineCount.coerceAtLeast(1)) * 0.72f * fontScaleFactor)
                        .coerceIn(minTextPx, maxTextPx)
                textPaint.textSize = sizePx

                if (block.lineCount == 1) {
                    val neededW = textPaint.measureText(block.thaiText) + pad * 2.5f
                    val currentW = right - left
                    if (neededW > currentW && currentW < dp(90)) {
                        val extra = min(neededW - currentW, dp(48).toFloat())
                        left = (left - extra / 2f).coerceAtLeast(0f)
                        right = (right + extra / 2f).coerceAtMost(width.toFloat())
                    }
                }

                drawRect.set(left, top, right, bottom)
                val availW = (drawRect.width() - pad * 2f).toInt().coerceAtLeast(1)
                val availH = (drawRect.height() - pad * 2f).coerceAtLeast(1f)

                bgPaint.color = block.bgColor
                canvas.drawRoundRect(drawRect, radius, radius, bgPaint)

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
