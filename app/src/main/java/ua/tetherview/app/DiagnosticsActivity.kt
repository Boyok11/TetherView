package ua.tetherview.app

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import ua.tetherview.app.ui.Ui

/** Діагностика: які USB-пристрої бачить телефон, режими карти захвату, лог для надсилання. */
class DiagnosticsActivity : Activity(), CaptureHub.Listener {
    private lateinit var logView: TextView
    private lateinit var scroll: ScrollView

    private fun dp(v: Int) = Ui.dp(this, v)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        CaptureHub.init(this)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        CaptureHub.addListener(this)
        logView.text = CaptureHub.logText()
        scrollDown()
    }

    override fun onPause() {
        CaptureHub.removeListener(this)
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
            "Інфо карти" to { CaptureHub.logDevices() },
            "Перепідключити" to { CaptureHub.reconnect() },
        ), Ui.matchWrap(this, 14))
        root.addView(buttonRow(
            "Поділитися логом" to { shareLog() },
            "Очистити" to { CaptureHub.clearLog(); logView.text = "" },
        ), Ui.matchWrap(this, 8))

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

    private fun buttonRow(a: Pair<String, () -> Unit>, b: Pair<String, () -> Unit>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val left = Ui.pillButton(this, a.first, primary = false, onClick = a.second).apply { textSize = 14f; minHeight = dp(44) }
        val right = Ui.pillButton(this, b.first, primary = false, onClick = b.second).apply { textSize = 14f; minHeight = dp(44) }
        row.addView(left, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = dp(8) })
        return row
    }

    private fun shareLog() {
        val text = CaptureHub.logText()
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "TetherView — лог діагностики")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(send, "Поділитися логом"))
    }
}
