package ua.tetherview.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ua.tetherview.app.ptp.FujiCamera
import ua.tetherview.app.ptp.Ptp
import ua.tetherview.app.ui.Ui

/**
 * Діагностика: показує, що вміє камера, дає надіслати будь-яку PTP-команду
 * і поділитися логом. Потрібна, щоб налаштувати live view під конкретну прошивку.
 */
class DiagnosticsActivity : Activity(), CameraHub.Listener {
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView
    private lateinit var opInput: EditText
    private lateinit var paramInput: EditText

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CameraHub.init(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        CameraHub.addListener(this)
        logView.text = CameraHub.logText()
        scrollDown()
    }

    override fun onPause() {
        CameraHub.removeListener(this)
        super.onPause()
    }

    override fun onLog(line: String) {
        logView.append(line + "\n")
        scrollDown()
    }

    private fun scrollDown() {
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            setPadding(dp(16), dp(20), dp(16), dp(12))
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
            isClickable = true
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(40), dp(40)))
        header.addView(Ui.text(this, "Діагностика USB", 20f, bold = true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        root.addView(header)

        root.addView(buttonRow(
            "Інфо камери" to { withCamera { showInfo(it) } },
            "Властивості" to { withCamera { dumpProps(it) } },
        ), Ui.matchWrap(this, 14))
        root.addView(buttonRow(
            "Тест live view" to { withCamera { testLive(it) } },
            "Скинути USB" to { withCamera { c -> CameraHub.log("USB reset: " + if (c.ptp.resetDevice()) "OK" else "помилка"); Thread.sleep(300); c.ptp.drain(); c.reopenSession() } },
        ), Ui.matchWrap(this, 8))
        root.addView(buttonRow(
            "Поділитися логом" to { shareLog() },
            "Очистити" to { CameraHub.clearLog(); logView.text = "" },
        ), Ui.matchWrap(this, 8))

        root.addView(Ui.text(this, "ДОВІЛЬНА PTP-КОМАНДА (hex)", 11f, Ui.TEXT_2, bold = true)
            .apply { letterSpacing = 0.08f }, Ui.matchWrap(this, 16))
        val custom = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        opInput = input("1009")
        paramInput = input("80000001")
        custom.addView(opInput, LinearLayout.LayoutParams(0, dp(46), 1f))
        custom.addView(paramInput, LinearLayout.LayoutParams(0, dp(46), 2f).apply { leftMargin = dp(8) })
        val send = Ui.pillButton(this, "▶", primary = true) { sendCustom() }
        custom.addView(send, LinearLayout.LayoutParams(dp(56), dp(46)).apply { leftMargin = dp(8) })
        send.minHeight = 0
        root.addView(custom, Ui.matchWrap(this, 8))

        scroll = ScrollView(this).apply {
            background = Ui.roundRect(Ui.SURFACE, dp(12).toFloat())
        }
        logView = TextView(this).apply {
            setTextColor(0xFFCFCFCF.toInt())
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        scroll.addView(logView)
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
            .apply { topMargin = dp(14) })
        return root
    }

    private fun input(hint: String): EditText = EditText(this).apply {
        this.hint = hint
        setHintTextColor(Ui.TEXT_3)
        setTextColor(Ui.TEXT)
        textSize = 14f
        typeface = Typeface.MONOSPACE
        isSingleLine = true
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        background = Ui.roundRect(Ui.SURFACE_2, dp(10).toFloat())
        setPadding(dp(12), 0, dp(12), 0)
    }

    private fun buttonRow(a: Pair<String, () -> Unit>, b: Pair<String, () -> Unit>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val left = Ui.pillButton(this, a.first, primary = false, onClick = a.second).apply { textSize = 14f; minHeight = dp(44) }
        val right = Ui.pillButton(this, b.first, primary = false, onClick = b.second).apply { textSize = 14f; minHeight = dp(44) }
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        return row
    }

    /** Виконує дію з камерою у фоновому потоці. */
    private fun withCamera(block: (FujiCamera) -> Unit) {
        val cam = CameraHub.camera
        if (cam == null) {
            CameraHub.log("Камеру не під'єднано (стан: ${CameraHub.state}, ${CameraHub.message})")
            return
        }
        CameraHub.executor.execute {
            try {
                block(cam)
            } catch (e: Exception) {
                CameraHub.log("Помилка: ${e.javaClass.simpleName}: ${e.message}")
            }
        }
    }

    private fun showInfo(cam: FujiCamera) {
        val i = cam.info ?: return CameraHub.log("DeviceInfo ще не отримано")
        val log = CameraHub::log
        log("── DeviceInfo ──")
        log("Виробник: ${i.manufacturer} · Модель: ${i.model}")
        log("Прошивка: ${i.deviceVersion} · S/N: ${i.serial}")
        log(String.format("PTP v%d, розширення 0x%X v%d: %s", i.standardVersion, i.vendorExtId, i.vendorExtVersion, i.vendorExtDesc))
        log("Операції (${i.operations.size}): " + i.operations.joinToString(" ") { op ->
            Ptp.hex4(op) + (Ptp.opName(op)?.let { "($it)" } ?: "")
        })
        log("Події (${i.events.size}): " + i.events.joinToString(" ") { Ptp.hex4(it) })
        log("Властивості (${i.properties.size}): " + i.properties.joinToString(" ") { Ptp.hex4(it) })
        log("Формати зйомки: " + i.captureFormats.joinToString(" ") { Ptp.hex4(it) })
        log("InitiateOpenCapture: " + if (cam.supportsOp(Ptp.OC_INITIATE_OPEN_CAPTURE)) "так" else "ні")
        log("Властивість D207 (режим керування): " + if (cam.supportsProp(Ptp.FUJI_PRIORITY_MODE)) "так" else "ні")
        val (readable, total) = cam.countReadableProps()
        log("Доступних для читання налаштувань: $readable з $total")
        if (total > 0 && readable * 4 < total) {
            log("⚠ Камера майже нічого не дозволяє читати. Імовірно, вибрано режим USB CARD READER або " +
                "USB RAW CONV./BACKUP RESTORE, а не USB TETHER SHOOTING.")
        }
    }

    private fun dumpProps(cam: FujiCamera) {
        val props = cam.info?.properties ?: return
        CameraHub.log("── Значення властивостей (${props.size}) ──")
        for (p in props) {
            val r = cam.tx(Ptp.OC_GET_DEVICE_PROP_VALUE, intArrayOf(p))
            CameraHub.log(Ptp.hex4(p) + " = " + if (r.ok) Ptp.hexDump(r.data, 24) else Ptp.responseName(r.code))
        }
    }

    private fun testLive(cam: FujiCamera) {
        CameraHub.log("── Тест live view ──")
        val method = cam.startLiveView()
        CameraHub.log("Спосіб: $method")
        var total = 0L
        var bytes = 0L
        var got = 0
        repeat(10) {
            val t = SystemClock.elapsedRealtime()
            val f = cam.grabLiveFrame()
            total += SystemClock.elapsedRealtime() - t
            if (f != null) {
                got++
                bytes += f.size
            }
        }
        cam.stopLiveView()
        if (got > 0) {
            CameraHub.log("Кадрів: $got/10, у середньому ${total / 10} мс і ${bytes / got / 1024} КБ на кадр")
        } else {
            CameraHub.log("Кадрів не отримано: ${cam.lastFrameError}")
        }
    }

    private fun sendCustom() {
        val op = opInput.text.toString().trim().ifEmpty { opInput.hint.toString() }.toIntOrNull(16)
        if (op == null) {
            CameraHub.log("Невірний код операції")
            return
        }
        val paramText = paramInput.text.toString().trim()
        val params = try {
            if (paramText.isEmpty()) IntArray(0)
            else paramText.split(Regex("[\\s,]+")).map { it.toLong(16).toInt() }.toIntArray()
        } catch (e: NumberFormatException) {
            CameraHub.log("Невірні параметри: $paramText")
            return
        }
        withCamera { cam ->
            CameraHub.log("→ ${Ptp.hex4(op)} ${params.joinToString(" ") { String.format("%08X", it) }}")
            val t = SystemClock.elapsedRealtime()
            val r = cam.tx(op, params)
            val ms = SystemClock.elapsedRealtime() - t
            CameraHub.log("← ${Ptp.responseName(r.code)} за $ms мс, параметри: " +
                r.params.joinToString(" ") { String.format("%08X", it) })
            val d = r.data
            if (d != null) {
                CameraHub.log("  дані ${d.size} байт: ${Ptp.hexDump(d, 64)}")
                val j = Ptp.findJpeg(d)
                if (j >= 0) CameraHub.log("  ✓ знайдено JPEG із зсувом $j")
            }
        }
    }

    private fun shareLog() {
        val text = CameraHub.logText()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "TetherView — лог діагностики")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Поділитися логом"))
    }
}
