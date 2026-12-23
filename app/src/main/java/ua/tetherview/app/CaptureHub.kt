package ua.tetherview.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Surface
import com.serenegiant.usb.Size
import com.serenegiant.usb.USBMonitor
import com.serenegiant.usb.UVCCamera
import com.serenegiant.usb.UVCParam
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** Режим, який оголошує карта захвату: роздільність, частота й тип стиснення. */
data class Mode(val type: Int, val width: Int, val height: Int, val fps: Int) {
    val isMjpeg get() = type == UVCCamera.UVC_VS_FRAME_MJPEG
    val label get() = "$width×$height · $fps fps · ${if (isMjpeg) "MJPEG" else "YUV"}"
    val shortLabel get() = "${height}p$fps"
    val key get() = "$type/$width/$height/$fps"
}

/**
 * Єдина точка доступу до HDMI-карти захвату (UVC), спільна для всіх екранів.
 * Усі звернення до самої карти йдуть одним робочим потоком, стан змінюється в головному.
 */
object CaptureHub {
    enum class State { DISCONNECTED, NEED_CAMERA_PERMISSION, CONNECTING, CONNECTED, ERROR }

    interface Listener {
        fun onCaptureState() {}
        fun onLog(line: String) {}
    }

    @Volatile var state = State.DISCONNECTED
        private set
    @Volatile var message = ""
        private set
    @Volatile var device: UsbDevice? = null
        private set
    @Volatile var modes: List<Mode> = emptyList()
        private set

    val deviceName: String
        get() = device?.productName?.trim()?.ifEmpty { null } ?: "HDMI-карта захвату"

    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Handler(HandlerThread("uvc").apply { start() }.looper)
    private val logBuf = StringBuilder()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    private var app: Context? = null
    private var usb: UsbManager? = null
    private var monitor: USBMonitor? = null

    // Лише з робочого потоку.
    private var camera: UVCCamera? = null
    private var control: USBMonitor.UsbControlBlock? = null

    private val monitorListener = object : USBMonitor.OnDeviceConnectListener {
        override fun onAttach(device: UsbDevice) {
            if (!isCaptureCard(device) || listeners.isEmpty()) return
            // Стан помилки не повторюємо самі: користувач міг щойно відмовити в доступі.
            if (state != State.ERROR) connect()
        }

        override fun onDetach(device: UsbDevice) {
            if (!isCaptureCard(device)) return
            val current = this@CaptureHub.device
            if (current != null && current.deviceName != device.deviceName) return
            log("Карту від'єднано")
            worker.post { closeCamera() }
            this@CaptureHub.device = null
            modes = emptyList()
            setState(State.DISCONNECTED, "")
        }

        override fun onDeviceOpen(device: UsbDevice, ctrlBlock: USBMonitor.UsbControlBlock, createNew: Boolean) {
            this@CaptureHub.device = device
            worker.post { openCamera(device, ctrlBlock) }
        }

        override fun onDeviceClose(device: UsbDevice?, ctrlBlock: USBMonitor.UsbControlBlock?) {}

        override fun onCancel(device: UsbDevice?) {
            log("Доступ до USB не надано")
            setState(State.ERROR, "Доступ до карти не надано.")
        }

        override fun onError(device: UsbDevice?, e: USBMonitor.USBException?) {
            log("Помилка USB: ${e?.message}")
            setState(State.ERROR, "Не вдалося відкрити USB-пристрій: ${e?.message}")
        }
    }

    fun init(context: Context) {
        if (app != null) return
        val ctx = context.applicationContext
        app = ctx
        usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        monitor = USBMonitor(ctx, monitorListener).apply { register() }
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    /** UVC-пристрій: має відеоінтерфейс (клас USB 14). */
    private fun isCaptureCard(d: UsbDevice): Boolean =
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_VIDEO }

    private fun findCard(): UsbDevice? = usb?.deviceList?.values?.firstOrNull { isCaptureCard(it) }

    /** Знаходить карту й під'єднується. [force] повторює спробу навіть після помилки. */
    fun connect(force: Boolean = false) {
        val ctx = app ?: return
        if (state == State.CONNECTED) return
        if (!force && (state == State.CONNECTING || state == State.ERROR)) return
        val dev = findCard()
        if (dev == null) {
            setState(State.DISCONNECTED, "")
            return
        }
        // Android видає доступ до UVC-пристроїв лише застосункам із дозволом «Камера».
        if (ctx.checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            setState(State.NEED_CAMERA_PERMISSION, "")
            return
        }
        log("Знайдено: ${describe(dev)}")
        setState(State.CONNECTING, "")
        monitor?.requestPermission(dev)
    }

    fun reconnect() {
        worker.post {
            closeCamera()
            main.post {
                modes = emptyList()
                setState(State.DISCONNECTED, "")
                connect(force = true)
            }
        }
    }

    private fun openCamera(dev: UsbDevice, ctrl: USBMonitor.UsbControlBlock) {
        if (camera != null) return
        try {
            val cam = UVCCamera(UVCParam(null, UVCCamera.getRecommendedPlatformQuirks()))
            val result = cam.open(ctrl)
            if (result != 0) {
                cam.destroy(true)
                ctrl.close(true)
                throw IllegalStateException(
                    if (result == UVCCamera.UVC_ERROR_BUSY) "карту вже використовує інший застосунок"
                    else "код UVC $result",
                )
            }
            camera = cam
            control = ctrl
            val found = cam.supportedSizeList.flatMap { s ->
                (s.fpsList + s.fps).filter { it > 0 }.distinct().map { Mode(s.type, s.width, s.height, it) }
            }.distinct()
            log("Режими карти (${found.size}):\n" + found.joinToString("\n") { "    " + it.label })
            if (found.isEmpty()) {
                closeCamera()
                throw IllegalStateException("карта не повідомила жодного підтримуваного режиму")
            }
            main.post {
                // Поки відкривали, карту могли висмикнути.
                if (device?.deviceName == dev.deviceName) {
                    modes = found
                    setState(State.CONNECTED, "")
                }
            }
        } catch (e: Throwable) {
            log("Помилка відкриття: ${e.message}")
            main.post { setState(State.ERROR, "Не вдалося відкрити карту: ${e.message}") }
        }
    }

    private fun closeCamera() {
        try { camera?.destroy(true) } catch (e: Throwable) { log("Закриття: ${e.message}") }
        try { control?.close(true) } catch (ignored: Throwable) {}
        camera = null
        control = null
    }

    /** Запускає потік на [surface]. [onError] викликається в головному потоці. */
    fun startPreview(surface: Surface, mode: Mode, onError: (String) -> Unit) {
        worker.post {
            try {
                val cam = camera ?: throw IllegalStateException("карту не під'єднано")
                cam.stopPreview()
                cam.setPreviewSize(Size(mode.type, mode.width, mode.height, mode.fps, listOf(mode.fps)))
                cam.setPreviewDisplay(surface)
                cam.startPreview()
                log("Старт: ${mode.label}")
            } catch (e: Throwable) {
                log("Режим ${mode.label} не запустився: ${e.message}")
                main.post { onError(e.message ?: e.toString()) }
            }
        }
    }

    /** Зупиняє потік і звільняє [surface]. */
    fun stopPreview(surface: Surface?) {
        worker.post {
            try { camera?.stopPreview() } catch (e: Throwable) { log("Зупинка: ${e.message}") }
            surface?.release()
        }
    }

    /**
     * Режими для автоматичного вибору, від найкращого: Full HD і нижче, 24–60 fps,
     * спершу 16:9, далі більша роздільність, більша частота, MJPEG.
     */
    fun autoModes(): List<Mode> {
        val usable = modes.filter { it.fps in 24..60 && it.width <= 1920 && it.height <= 1080 }
        return usable.ifEmpty { modes }.sortedWith(
            compareByDescending<Mode> { it.width * 9 == it.height * 16 }
                .thenByDescending { it.width * it.height }
                .thenByDescending { it.fps }
                .thenByDescending { it.isMjpeg },
        ).take(5)
    }

    /** Режим, вибраний вручну для цієї моделі карти; null — автоматично. */
    var savedMode: Mode?
        get() {
            val key = prefs()?.getString(prefKey(), null) ?: return null
            return modes.firstOrNull { it.key == key }
        }
        set(v) { prefs()?.edit()?.putString(prefKey(), v?.key)?.apply() }

    private fun prefs() = app?.getSharedPreferences("modes", Context.MODE_PRIVATE)
    private fun prefKey() = device?.let { "${it.vendorId}:${it.productId}" } ?: "none"

    fun describe(d: UsbDevice): String = String.format(
        Locale.US, "%s %s (%04X:%04X, USB %s)",
        d.manufacturerName ?: "", d.productName ?: "без назви", d.vendorId, d.productId, d.version,
    ).trim()

    /** Записує в лог усі USB-пристрої та їхні інтерфейси. */
    fun logDevices() {
        val all = usb?.deviceList?.values.orEmpty()
        log("── USB-пристрої: ${all.size} ──")
        for (d in all) {
            log(describe(d) + if (isCaptureCard(d)) " — відеозахват" else "")
            for (i in 0 until d.interfaceCount) {
                val f = d.getInterface(i)
                val eps = (0 until f.endpointCount).joinToString(" ") {
                    val e = f.getEndpoint(it)
                    "ep%02X/type%d/%d".format(e.address, e.type, e.maxPacketSize)
                }
                log("    if${f.id}.${f.alternateSetting} клас ${f.interfaceClass}/${f.interfaceSubclass} $eps")
            }
        }
        if (all.isEmpty()) log("Телефон не бачить жодного USB-пристрою: перевірте карту, перехідник і OTG.")
        log("Стан: $state $message")
        for (m in modes) log("    " + m.label)
    }

    private fun setState(s: State, msg: String) {
        state = s
        message = msg
        main.post { for (l in listeners) l.onCaptureState() }
    }

    fun log(text: String) {
        Log.d("TetherView", text)
        val line: String
        synchronized(logBuf) {
            line = timeFmt.format(Date()) + "  " + text
            logBuf.append(line).append('\n')
            if (logBuf.length > 300_000) logBuf.delete(0, logBuf.length - 200_000)
        }
        main.post { for (l in listeners) l.onLog(line) }
    }

    fun logText(): String = synchronized(logBuf) { logBuf.toString() }
    fun clearLog() { synchronized(logBuf) { logBuf.setLength(0) } }
}
