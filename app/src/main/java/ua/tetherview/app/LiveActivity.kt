package ua.tetherview.app

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.MediaStore
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import ua.tetherview.app.ui.Histogram
import ua.tetherview.app.ui.MonitorView
import ua.tetherview.app.ui.Ui

/** Екран монітора: зображення з карти захвату на весь екран і бічна панель інструментів. */
class LiveActivity : Activity(), CaptureHub.Listener, TextureView.SurfaceTextureListener {
    private lateinit var monitor: MonitorView
    private lateinit var titleText: TextView
    private lateinit var fpsText: TextView
    private lateinit var modeBtn: ToolButton
    private lateinit var sidePanel: View
    private lateinit var topBar: View
    private var hintShown = false

    private val overlay get() = monitor.hud
    private val handler = Handler(Looper.getMainLooper())

    private var resumed = false
    private var surface: Surface? = null
    private var candidates: List<Mode> = emptyList()
    private var candidate = 0
    private var mode: Mode? = null

    private var frames = 0
    private var startedAt = 0L
    private var lastFrameAt = 0L
    private var lastHistAt = 0L
    private var fpsFrames = 0
    private var fpsSince = 0L
    private val histBitmap: Bitmap by lazy { Bitmap.createBitmap(160, 90, Bitmap.Config.ARGB_8888) }

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CaptureHub.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        monitor.video.surfaceTextureListener = this
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        CaptureHub.addListener(this)
        CaptureHub.connect()
        onCaptureState()
    }

    override fun onPause() {
        resumed = false
        stop()
        CaptureHub.removeListener(this)
        super.onPause()
    }

    override fun onCaptureState() {
        titleText.text = CaptureHub.deviceName
        if (CaptureHub.state == CaptureHub.State.CONNECTED) {
            start()
            return
        }
        stop()
        overlay.message = when (CaptureHub.state) {
            CaptureHub.State.CONNECTING -> "Під'єднання до карти…"
            CaptureHub.State.ERROR -> CaptureHub.message
            CaptureHub.State.NEED_CAMERA_PERMISSION -> "Потрібен дозвіл «Камера».\nПоверніться на головний екран."
            else -> "Карту захвату від'єднано"
        }
    }

    /** Ховає або повертає панелі; без них відео займає весь екран. */
    private fun toggleUi() {
        val show = sidePanel.visibility != View.VISIBLE
        val v = if (show) View.VISIBLE else View.GONE
        sidePanel.visibility = v
        topBar.visibility = v
        monitor.layoutParams = (monitor.layoutParams as FrameLayout.LayoutParams).apply {
            rightMargin = if (show) dp(PANEL_DP) else 0
        }
        if (!show && !hintShown) {
            hintShown = true
            Toast.makeText(this, "Двічі торкніться екрана, щоб повернути панелі", Toast.LENGTH_SHORT).show()
        }
    }

    // ── Потік ──

    private fun start() {
        if (!resumed || surface != null || !monitor.video.isAvailable) return
        if (CaptureHub.state != CaptureHub.State.CONNECTED) return
        val manual = CaptureHub.savedMode
        candidates = if (manual != null) listOf(manual) else CaptureHub.autoModes()
        candidate = 0
        surface = Surface(monitor.video.surfaceTexture)
        startCandidate()
    }

    private fun startCandidate() {
        val s = surface ?: return
        val m = candidates.getOrNull(candidate) ?: return
        mode = m
        frames = 0
        fpsFrames = 0
        startedAt = SystemClock.elapsedRealtime()
        fpsSince = startedAt
        fpsText.text = ""
        modeBtn.setLabel(m.shortLabel)
        monitor.setVideoSize(m.width, m.height)
        overlay.message = "Запуск ${m.label}…"
        CaptureHub.startPreview(s, m) { error ->
            if (surface === s && mode === m) nextCandidate(error)
        }
        handler.removeCallbacks(watchdog)
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    /** Режим не дав зображення: пробуємо наступний, а якщо їх немає — пояснюємо, що перевірити. */
    private fun nextCandidate(reason: String) {
        CaptureHub.log("${mode?.label}: $reason")
        if (candidate + 1 < candidates.size) {
            candidate++
            startCandidate()
        } else {
            handler.removeCallbacks(watchdog)
            overlay.message = "Карта не передає зображення.\n" +
                "Перевірте HDMI-кабель і чи ввімкнено камеру,\nабо виберіть інший режим праворуч."
        }
    }

    private fun stop() {
        handler.removeCallbacks(watchdog)
        val s = surface ?: return
        surface = null
        mode = null
        fpsText.text = ""
        CaptureHub.stopPreview(s)
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (surface == null) return
            val now = SystemClock.elapsedRealtime()
            if (frames < MIN_FRAMES) {
                if (now - startedAt > START_TIMEOUT_MS) {
                    nextCandidate("немає кадрів")
                    return
                }
            } else if (now - lastFrameAt > STALL_MS) {
                fpsText.text = ""
                overlay.message = "Кадри перестали надходити.\nПеревірте камеру та HDMI-кабель."
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) = start()
    override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {}
    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
        stop()
        return true
    }

    override fun onSurfaceTextureUpdated(st: SurfaceTexture) {
        val m = mode ?: return
        val now = SystemClock.elapsedRealtime()
        lastFrameAt = now
        frames++
        // Після зупинки попереднього режиму бібліотека малює чорний кадр, тому перші не враховуємо.
        if (frames < MIN_FRAMES) return
        overlay.message = null
        fpsFrames++
        if (now - fpsSince >= 1000) {
            fpsText.text = String.format("%.0f fps · %d×%d", fpsFrames * 1000f / (now - fpsSince), m.width, m.height)
            fpsFrames = 0
            fpsSince = now
        }
        if (overlay.showHistogram && now - lastHistAt >= HIST_MS) {
            lastHistAt = now
            monitor.video.getBitmap(histBitmap)
            overlay.setHistogram(Histogram.compute(histBitmap))
        }
    }

    private fun chooseMode() {
        val list = CaptureHub.modes.sortedWith(
            compareByDescending<Mode> { it.width * it.height }.thenByDescending { it.fps }.thenByDescending { it.isMjpeg },
        )
        if (list.isEmpty()) {
            Toast.makeText(this, "Карту не під'єднано", Toast.LENGTH_SHORT).show()
            return
        }
        val items = (listOf("Автоматично") + list.map { it.label }).toTypedArray()
        val checked = CaptureHub.savedMode?.let { list.indexOf(it) + 1 } ?: 0
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Режим карти")
            .setSingleChoiceItems(items, checked) { dialog, i ->
                dialog.dismiss()
                CaptureHub.savedMode = if (i == 0) null else list[i - 1]
                stop()
                start()
            }
            .setNegativeButton("Скасувати", null)
            .show()
    }

    private fun buildUi(): View {
        val panelW = dp(PANEL_DP)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        monitor = MonitorView(this)
        root.addView(monitor, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply { rightMargin = panelW })

        val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onDoubleTap(e: MotionEvent): Boolean {
                toggleUi()
                return true
            }
        })
        monitor.setOnTouchListener { _, e -> taps.onTouchEvent(e) }

        // Бічна панель інструментів
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF0A0A0A.toInt())
            setPadding(0, dp(10), 0, dp(14))
        }
        val gridBtn = ToolButton(this, R.drawable.ic_grid, "Сітка")
        gridBtn.setOnClickListener {
            overlay.showGrid = !overlay.showGrid
            gridBtn.setActive(overlay.showGrid)
        }
        val frameBtn = ToolButton(this, R.drawable.ic_frame, "Рамка")
        frameBtn.setOnClickListener {
            val g = overlay.nextGuide()
            frameBtn.setActive(g != null)
            frameBtn.setLabel(g?.label ?: "Рамка")
        }
        val histBtn = ToolButton(this, R.drawable.ic_histogram, "Гістограма")
        histBtn.setOnClickListener {
            overlay.showHistogram = !overlay.showHistogram
            histBtn.setActive(overlay.showHistogram)
        }
        modeBtn = ToolButton(this, R.drawable.ic_mode, "Режим")
        modeBtn.setOnClickListener { chooseMode() }
        for (b in listOf(gridBtn, frameBtn, histBtn, modeBtn)) {
            panel.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        val save = FrameLayout(this).apply {
            background = RippleDrawable(
                ColorStateList.valueOf(0x44FFFFFF),
                Ui.oval(Color.TRANSPARENT, dp(2), Color.WHITE),
                Ui.oval(Color.WHITE),
            )
            isClickable = true
            setOnClickListener { saveFrame() }
            addView(ImageView(this@LiveActivity).apply {
                setImageResource(R.drawable.ic_camera)
                setColorFilter(Color.WHITE)
            }, FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
        }
        panel.addView(save, LinearLayout.LayoutParams(dp(60), dp(60)).apply { topMargin = dp(8) })
        panel.addView(Ui.text(this, "Кадр", 10f, Ui.TEXT_2), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(6) })
        sidePanel = panel
        root.addView(panel, FrameLayout.LayoutParams(panelW, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.END))

        // Верхня панель
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xCC000000.toInt(), 0x00000000),
            )
            setPadding(dp(6), dp(6), dp(16), dp(20))
        }
        val close = ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null)
            isClickable = true
            setOnClickListener { finish() }
        }
        top.addView(close, LinearLayout.LayoutParams(dp(44), dp(44)))
        titleText = Ui.text(this, "HDMI", 15f, bold = true)
        top.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { leftMargin = dp(4) })
        fpsText = Ui.text(this, "", 12f, Ui.TEXT_2).apply { typeface = Typeface.MONOSPACE }
        top.addView(fpsText)
        topBar = top
        root.addView(top, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP,
        ).apply { rightMargin = panelW })

        return root
    }

    private fun saveFrame() {
        val m = mode
        val bmp = if (m != null && frames >= MIN_FRAMES) monitor.video.getBitmap(m.width, m.height) else null
        if (bmp == null) {
            Toast.makeText(this, "Ще немає кадру", Toast.LENGTH_SHORT).show()
            return
        }
        Thread {
            val ok = try {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "TetherView_${System.currentTimeMillis()}.jpg")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/TetherView")
                }
                val uri = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                    ?: throw IllegalStateException("MediaStore")
                contentResolver.openOutputStream(uri)?.use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                    ?: throw IllegalStateException("MediaStore")
                true
            } catch (e: Exception) {
                CaptureHub.log("Не вдалося зберегти кадр: ${e.message}")
                false
            }
            runOnUiThread {
                Toast.makeText(this, if (ok) "Кадр збережено в Галерею" else "Не вдалося зберегти кадр", Toast.LENGTH_SHORT).show()
            }
        }.start()
    }

    @Suppress("DEPRECATION")
    private fun hideSystemUi() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }

    private companion object {
        const val PANEL_DP = 88
        const val MIN_FRAMES = 3
        const val WATCHDOG_MS = 500L
        const val START_TIMEOUT_MS = 5000L
        const val STALL_MS = 2000L
        const val HIST_MS = 150L
    }
}

/** Кнопка бічної панелі: іконка + підпис, активна — біла, неактивна — сіра. */
class ToolButton(ctx: Context, icon: Int, label: String) : LinearLayout(ctx) {
    private val img = ImageView(ctx)
    private val labelView = Ui.text(ctx, label, 10f, Ui.ICON_OFF)

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        img.setImageResource(icon)
        addView(img, LayoutParams(Ui.dp(ctx, 24), Ui.dp(ctx, 24)))
        addView(labelView, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
            .apply { topMargin = Ui.dp(ctx, 5) })
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), null, null)
        isClickable = true
        setActive(false)
    }

    fun setActive(active: Boolean) {
        val c = if (active) Ui.TEXT else Ui.ICON_OFF
        img.setColorFilter(c)
        labelView.setTextColor(c)
    }

    fun setLabel(s: String) {
        labelView.text = s
    }
}
