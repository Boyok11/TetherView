package ua.tetherview.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ua.tetherview.app.ui.Ui

/** Головний екран: картка карти захвату, кнопки «Трансляція» та «Діагностика», інструкція. */
class MainActivity : Activity(), CaptureHub.Listener {
    private lateinit var nameText: TextView
    private lateinit var statusDot: GradientDrawable
    private lateinit var statusText: TextView
    private lateinit var detailsText: TextView
    private lateinit var liveBtn: TextView
    private var cameraAsked = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CaptureHub.init(this)
        setContentView(buildUi())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            CaptureHub.connect(force = true)
        }
    }

    override fun onResume() {
        super.onResume()
        CaptureHub.addListener(this)
        render()
        CaptureHub.connect()
    }

    override fun onPause() {
        CaptureHub.removeListener(this)
        super.onPause()
    }

    override fun onCaptureState() {
        render()
        if (CaptureHub.state == CaptureHub.State.NEED_CAMERA_PERMISSION && !cameraAsked) {
            cameraAsked = true
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == REQUEST_CAMERA && results.firstOrNull() == PackageManager.PERMISSION_GRANTED) CaptureHub.connect()
    }

    private fun onCardTap() {
        if (CaptureHub.state != CaptureHub.State.NEED_CAMERA_PERMISSION) {
            CaptureHub.connect(force = true)
        } else if (shouldShowRequestPermissionRationale(Manifest.permission.CAMERA)) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        } else {
            // Android більше не показує запит, лишаються тільки налаштування застосунку.
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(32), dp(20), dp(28))
        }
        root.addView(Ui.text(this, "TetherView", 28f, bold = true))
        root.addView(Ui.text(this, "Монітор камери через HDMI-карту захвату", 14f, Ui.TEXT_2), Ui.matchWrap(this, 6))

        // Картка карти захвату
        val card = Ui.card(this).apply {
            isClickable = true
            setOnClickListener { onCardTap() }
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
        nameText = Ui.text(this, "Карту не під'єднано", 20f, bold = true)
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
            "На X-T4 у меню MOVIE SETTING: 4K MOVIE OUTPUT → 4K на карту, FHD на HDMI. Для чистої картинки вимкніть HDMI OUTPUT INFO DISPLAY.",
            "З'єднайте камеру з картою захвату кабелем micro-HDMI ↔ HDMI.",
            "Вставте карту захвату в USB-C телефона й увімкніть камеру.",
            "Дозвольте доступ до «Камери» та USB-пристрою. Android вважає карту захвату зовнішньою камерою.",
            "Натисніть «Трансляція».",
        )
        steps.forEachIndexed { i, s -> help.addView(stepRow(i + 1, s), Ui.matchWrap(this, if (i == 0) 0 else 14)) }
        root.addView(help, Ui.matchWrap(this, 10))
        root.addView(Ui.text(this, "Версія ${packageManager.getPackageInfo(packageName, 0).versionName} · дослідна збірка", 12f, Ui.TEXT_3), Ui.matchWrap(this, 20))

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
        val st = CaptureHub.state
        val dev = CaptureHub.device
        nameText.text = if (dev != null) CaptureHub.deviceName else "Карту не під'єднано"
        val (color, label) = when (st) {
            CaptureHub.State.CONNECTED -> Ui.OK to "Готово до трансляції"
            CaptureHub.State.CONNECTING -> Ui.WARN to "Під'єднання…"
            CaptureHub.State.NEED_CAMERA_PERMISSION -> Ui.WARN to "Потрібен дозвіл «Камера»"
            CaptureHub.State.ERROR -> Ui.ERR to "Помилка"
            CaptureHub.State.DISCONNECTED -> Ui.TEXT_2 to "Очікування USB"
        }
        statusDot.setColor(color)
        statusText.text = label
        detailsText.text = when (st) {
            CaptureHub.State.CONNECTED ->
                "Режим: " + (CaptureHub.savedMode ?: CaptureHub.autoModes().firstOrNull())?.label
            CaptureHub.State.ERROR -> CaptureHub.message + "\n\nПерепід'єднайте карту або торкніться картки."
            CaptureHub.State.NEED_CAMERA_PERMISSION -> "Торкніться картки, щоб дати дозвіл."
            else -> "Вставте HDMI-карту захвату, застосунок знайде її автоматично."
        }
        val ready = st == CaptureHub.State.CONNECTED
        liveBtn.isEnabled = ready
        liveBtn.alpha = if (ready) 1f else 0.35f
    }

    private companion object {
        const val REQUEST_CAMERA = 1
    }
}
