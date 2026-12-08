package ua.tetherview.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ua.tetherview.app.ui.Ui

/** Головний екран: картка камери, кнопки «Трансляція» та «Діагностика», інструкція. */
class MainActivity : Activity(), CameraHub.Listener {
    private lateinit var nameText: TextView
    private lateinit var statusDot: GradientDrawable
    private lateinit var statusText: TextView
    private lateinit var detailsText: TextView
    private lateinit var liveBtn: TextView
    private var permissionAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CameraHub.init(this)
        setContentView(buildUi())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            permissionAsked = false
            CameraHub.ensureConnected(askPermission = true)
        }
    }

    override fun onResume() {
        super.onResume()
        CameraHub.addListener(this)
        render()
        CameraHub.ensureConnected(askPermission = !permissionAsked)
        permissionAsked = true
    }

    override fun onPause() {
        CameraHub.removeListener(this)
        super.onPause()
    }

    override fun onCameraState() = render()

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(28))
        }
        root.addView(Ui.text(this, "TetherView", 28f, bold = true))
        root.addView(Ui.text(this, "Живе зображення з камери по USB", 14f, Ui.TEXT_2), Ui.matchWrap(this, 6))

        // Картка камери
        val card = Ui.card(this).apply {
            isClickable = true
            setOnClickListener {
                CameraHub.ensureConnected(askPermission = true)
            }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconBox = FrameLayout(this).apply { background = Ui.roundRect(Ui.SURFACE_2, dp(16).toFloat()) }
        val icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_camera)
            setColorFilter(Ui.TEXT)
        }
        iconBox.addView(icon, FrameLayout.LayoutParams(dp(32), dp(32), Gravity.CENTER))
        row.addView(iconBox, LinearLayout.LayoutParams(dp(64), dp(64)))

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), 0, 0, 0)
        }
        nameText = Ui.text(this, "Камера не під'єднана", 20f, bold = true)
        col.addView(nameText)
        val st = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        statusDot = Ui.oval(Ui.TEXT_2)
        st.addView(View(this).apply { background = statusDot }, LinearLayout.LayoutParams(dp(8), dp(8)))
        statusText = Ui.text(this, "Очікування USB", 13f, Ui.TEXT_2)
        st.addView(statusText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { leftMargin = dp(8) })
        col.addView(st, Ui.matchWrap(this, 8))
        row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(row)

        detailsText = Ui.text(this, "", 13f, Ui.TEXT_2).apply { setLineSpacing(0f, 1.3f) }
        card.addView(detailsText, Ui.matchWrap(this, 16))
        root.addView(card, Ui.matchWrap(this, 28))

        liveBtn = Ui.pillButton(this, "Трансляція", primary = true) {
            startActivity(Intent(this, LiveActivity::class.java))
        }
        root.addView(liveBtn, Ui.matchWrap(this, 20))
        val diagBtn = Ui.pillButton(this, "Діагностика USB", primary = false) {
            startActivity(Intent(this, DiagnosticsActivity::class.java))
        }
        root.addView(diagBtn, Ui.matchWrap(this, 12))

        // Інструкція
        root.addView(Ui.text(this, "ЯК ПІД'ЄДНАТИ", 12f, Ui.TEXT_2, bold = true).apply { letterSpacing = 0.08f },
            Ui.matchWrap(this, 36))
        val help = Ui.card(this)
        val steps = listOf(
            "На камері: SET UP → CONNECTION SETTING → PC CONNECTION MODE → USB TETHER SHOOTING AUTO.",
            "Під'єднайте камеру до телефона кабелем USB-C ↔ USB-C.",
            "У системному вікні дозвольте TetherView доступ до камери.",
            "Натисніть «Трансляція».",
        )
        steps.forEachIndexed { i, s -> help.addView(stepRow(i + 1, s), Ui.matchWrap(this, if (i == 0) 0 else 14)) }
        root.addView(help, Ui.matchWrap(this, 10))
        root.addView(Ui.text(this, "Версія 0.1 · дослідна збірка", 12f, Ui.TEXT_3), Ui.matchWrap(this, 20))

        return ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(Color.BLACK)
            addView(root)
        }
    }

    private fun stepRow(n: Int, s: String): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val num = Ui.text(this, n.toString(), 12f, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.oval(Ui.SURFACE_2)
        }
        row.addView(num, LinearLayout.LayoutParams(dp(24), dp(24)))
        row.addView(Ui.text(this, s, 14f, Ui.TEXT).apply { setLineSpacing(0f, 1.2f) },
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(12) })
        return row
    }

    private fun render() {
        val cam = CameraHub.camera
        val st = CameraHub.state
        nameText.text = cam?.displayName ?: "Камера не під'єднана"
        val (color, label) = when (st) {
            CameraHub.State.CONNECTED -> Ui.OK to "Під'єднано по USB"
            CameraHub.State.CONNECTING -> Ui.WARN to "Під'єднання…"
            CameraHub.State.ERROR -> Ui.ERR to "Помилка"
            CameraHub.State.DISCONNECTED -> Ui.TEXT_2 to "Очікування USB"
        }
        statusDot.setColor(color)
        statusText.text = label
        val info = cam?.info
        detailsText.text = when {
            info != null -> "Серійний №: ${info.serial.ifBlank { "—" }}\nПрошивка: ${info.deviceVersion.ifBlank { "—" }}"
            st == CameraHub.State.ERROR -> CameraHub.message + "\n\nПеревірте режим USB на камері та кабель, потім торкніться картки."
            else -> "Під'єднайте камеру — застосунок знайде її автоматично."
        }
        val ready = st == CameraHub.State.CONNECTED
        liveBtn.isEnabled = ready
        liveBtn.alpha = if (ready) 1f else 0.35f
    }
}
