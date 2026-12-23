package ua.tetherview.app.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup

/** Вікно монітора: відео з карти захвату, вписане з правильними пропорціями, і накладки поверх. */
class MonitorView(ctx: Context) : ViewGroup(ctx) {
    val video = TextureView(ctx)
    val hud = OverlayView(ctx)
    private var videoW = 16
    private var videoH = 9

    init {
        setBackgroundColor(Color.BLACK)
        addView(video)
        addView(hud)
    }

    fun setVideoSize(w: Int, h: Int) {
        videoW = w
        videoH = h
        requestLayout()
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        val s = minOf(w.toFloat() / videoW, h.toFloat() / videoH)
        video.measure(exactly((videoW * s).toInt()), exactly((videoH * s).toInt()))
        hud.measure(exactly(w), exactly(h))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val vl = (r - l - video.measuredWidth) / 2
        val vt = (b - t - video.measuredHeight) / 2
        video.layout(vl, vt, vl + video.measuredWidth, vt + video.measuredHeight)
        hud.layout(0, 0, r - l, b - t)
        hud.setVideoRect(video.left, video.top, video.right, video.bottom)
    }

    private fun exactly(v: Int) = MeasureSpec.makeMeasureSpec(maxOf(1, v), MeasureSpec.EXACTLY)
}

/** Накладки монітора: сітка, рамки кадрування, гістограма, повідомлення. */
class OverlayView(ctx: Context) : View(ctx) {

    class Guide(val label: String, val ratio: Float)

    private val guides = listOf(
        Guide("16:9", 16f / 9f), Guide("9:16", 9f / 16f), Guide("4:5", 4f / 5f),
        Guide("1:1", 1f), Guide("2.39:1", 2.39f),
    )
    private var guideIndex = -1
    val guide: Guide? get() = guides.getOrNull(guideIndex)

    fun nextGuide(): Guide? {
        guideIndex = if (guideIndex + 1 >= guides.size) -1 else guideIndex + 1
        invalidate()
        return guide
    }

    var showGrid = false
        set(v) { field = v; invalidate() }
    var showHistogram = false
        set(v) { field = v; invalidate() }
    var message: String? = null
        set(v) { if (field != v) { field = v; invalidate() } }

    private var hist: FloatArray? = null

    fun setHistogram(h: FloatArray) {
        hist = h
        invalidate()
    }

    fun setVideoRect(l: Int, t: Int, r: Int, b: Int) {
        img.set(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
        invalidate()
    }

    private val d = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x99FFFFFF.toInt(); strokeWidth = 1f * d; style = Paint.Style.STROKE
    }
    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; strokeWidth = 1.5f * d; style = Paint.Style.STROKE
    }
    private val shadePaint = Paint().apply { color = 0x99000000.toInt() }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = 12f * d; typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    private val msgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFB0B0B0.toInt(); textSize = 15f * d; textAlign = Paint.Align.CENTER
    }
    private val histBg = Paint().apply { color = 0x99000000.toInt() }
    private val histBar = Paint().apply { color = 0xD9FFFFFF.toInt() }

    private val img = RectF()
    private val area = RectF()

    override fun onDraw(c: Canvas) {
        area.set(img)
        val g = guide
        if (g != null) drawGuide(c, g)
        if (showGrid) drawGrid(c)
        if (showHistogram) drawHistogram(c)
        drawMessage(c)
    }

    private fun drawMessage(c: Canvas) {
        val m = message ?: return
        val lines = m.split('\n')
        c.drawRect(img, shadePaint)
        var y = height / 2f - (lines.size - 1) * 11f * d
        for (line in lines) {
            c.drawText(line, width / 2f, y, msgPaint)
            y += 22f * d
        }
    }

    private fun drawGuide(c: Canvas, g: Guide) {
        val ir = img.width() / img.height()
        if (ir > g.ratio) {
            val w = img.height() * g.ratio
            area.set(img.centerX() - w / 2f, img.top, img.centerX() + w / 2f, img.bottom)
        } else {
            val h = img.width() / g.ratio
            area.set(img.left, img.centerY() - h / 2f, img.right, img.centerY() + h / 2f)
        }
        c.drawRect(img.left, img.top, img.right, area.top, shadePaint)
        c.drawRect(img.left, area.bottom, img.right, img.bottom, shadePaint)
        c.drawRect(img.left, area.top, area.left, area.bottom, shadePaint)
        c.drawRect(area.right, area.top, img.right, area.bottom, shadePaint)
        c.drawRect(area, guidePaint)
        c.drawText(g.label, area.left + 8f * d, area.bottom - 8f * d, labelPaint)
    }

    private fun drawGrid(c: Canvas) {
        for (i in 1..2) {
            val x = area.left + area.width() * i / 3f
            val y = area.top + area.height() * i / 3f
            c.drawLine(x, area.top, x, area.bottom, linePaint)
            c.drawLine(area.left, y, area.right, y, linePaint)
        }
    }

    private fun drawHistogram(c: Canvas) {
        val h = hist ?: return
        val w = 128f * d
        val ht = 56f * d
        val left = img.left + 12f * d
        val bottom = img.bottom - 12f * d
        val top = bottom - ht
        c.drawRect(left, top, left + w, bottom, histBg)
        val bw = w / h.size
        for (i in h.indices) {
            val bh = h[i] * (ht - 6f * d)
            c.drawRect(left + i * bw, bottom - 3f * d - bh, left + (i + 1) * bw, bottom - 3f * d, histBar)
        }
    }
}

/** Гістограма яскравості (64 стовпчики, нормовано до 0..1). */
object Histogram {
    fun compute(src: Bitmap): FloatArray {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val bins = IntArray(64)
        for (p in px) {
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val y = (r * 299 + g * 587 + b * 114) / 1000
            bins[y shr 2]++
        }
        val max = bins.maxOrNull()?.coerceAtLeast(1) ?: 1
        return FloatArray(64) { bins[it].toFloat() / max }
    }
}
