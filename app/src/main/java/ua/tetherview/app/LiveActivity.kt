package ua.tetherview.app

import android.app.Activity
import android.content.ContentValues
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.view.Gravity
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
import ua.tetherview.app.ui.LiveView
import ua.tetherview.app.ui.Ui

/** Екран трансляції: живе зображення на весь екран і бічна панель інструментів. */
class LiveActivity : Activity(), CameraHub.Listener {
    private lateinit var live: LiveView
    private lateinit var titleText: TextView
    private lateinit var fpsText: TextView

    @Volatile private var running = false
    private var loop: Thread? = null
    @Volatile private var lastJpeg: ByteArray? = null

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CameraHub.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(buildUi())
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        CameraHub.addListener(this)
        titleText.text = CameraHub.camera?.displayName ?: "Камера"
        startLoop()
    }

    override fun onPause() {
        stopLoop()
        CameraHub.removeListener(this)
        super.onPause()
    }

    override fun onCameraState() {
        if (CameraHub.camera == null) {
            stopLoop()
            live.message = "Камеру від'єднано"
            fpsText.text = ""
        }
    }

    private fun buildUi(): View {
        val panelW = dp(88)
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }

        live = LiveView(this)
        root.addView(live, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ).apply { rightMargin = panelW })

        // Бічна панель інструментів
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF0A0A0A.toInt())
            setPadding(0, dp(10), 0, dp(14))
        }
        val gridBtn = ToolButton(this, R.drawable.ic_grid, "Сітка")
        gridBtn.setOnClickListener {
            live.showGrid = !live.showGrid
            gridBtn.setActive(live.showGrid)
        }
        val frameBtn = ToolButton(this, R.drawable.ic_frame, "Рамка")
        frameBtn.setOnClickListener {
            val g = live.nextGuide()
            frameBtn.setActive(g != null)
            frameBtn.setLabel(g?.label ?: "Рамка")
        }
        val histBtn = ToolButton(this, R.drawable.ic_histogram, "Гістограма")
        histBtn.setOnClickListener {
            live.showHistogram = !live.showHistogram
            histBtn.setActive(live.showHistogram)
        }
        for (b in listOf(gridBtn, frameBtn, histBtn)) {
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
        titleText = Ui.text(this, "Камера", 15f, bold = true)
        top.addView(titleText, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            .apply { leftMargin = dp(4) })
        fpsText = Ui.text(this, "", 12f, Ui.TEXT_2).apply { typeface = Typeface.MONOSPACE }
        top.addView(fpsText)
        root.addView(top, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP,
        ).apply { rightMargin = panelW })

        return root
    }

    private fun startLoop() {
        if (running) return
        val cam = CameraHub.camera
        if (cam == null) {
            live.message = "Камеру не під'єднано.\nПоверніться назад і під'єднайте кабель."
            return
        }
        running = true
        live.message = "Запуск live view…"
        loop = Thread {
            var started = false
            try {
                val method = cam.startLiveView()
                started = true
                CameraHub.log("Live view працює (спосіб: $method)")
                live.message = null
                var fails = 0
                var frames = 0
                var t0 = SystemClock.elapsedRealtime()
                while (running) {
                    var jpeg: ByteArray? = null
                    try {
                        jpeg = cam.grabLiveFrame()
                    } catch (e: Exception) {
                        CameraHub.log("Кадр: ${e.message}")
                    }
                    if (jpeg == null) {
                        fails++
                        if (fails > 40) throw IllegalStateException("кадри перестали надходити (${cam.lastFrameError})")
                        Thread.sleep(30)
                        continue
                    }
                    fails = 0
                    val bmp = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: continue
                    val hist = if (live.showHistogram) Histogram.compute(bmp) else null
                    lastJpeg = jpeg
                    live.setFrame(bmp, hist)
                    frames++
                    val now = SystemClock.elapsedRealtime()
                    if (now - t0 >= 1000) {
                        val fps = frames * 1000f / (now - t0)
                        frames = 0
                        t0 = now
                        val label = String.format("%.0f fps · %d×%d", fps, bmp.width, bmp.height)
                        runOnUiThread { fpsText.text = label }
                    }
                }
            } catch (ignored: InterruptedException) {
            } catch (e: Exception) {
                if (running) {
                    CameraHub.log("Live view зупинено: ${e.message}")
                    live.message = "Помилка: ${e.message}"
                }
            } finally {
                if (started) {
                    try { cam.stopLiveView() } catch (ignored: Exception) {}
                }
                running = false
            }
        }.apply {
            name = "liveview"
            start()
        }
    }

    private fun stopLoop() {
        running = false
        val t = loop ?: return
        loop = null
        try { t.join(2000) } catch (ignored: InterruptedException) {}
    }

    private fun saveFrame() {
        val jpeg = lastJpeg
        if (jpeg == null) {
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
                contentResolver.openOutputStream(uri)?.use { it.write(jpeg) }
                true
            } catch (e: Exception) {
                CameraHub.log("Не вдалося зберегти кадр: ${e.message}")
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
