package ua.tetherview.app

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import ua.tetherview.app.ptp.FujiCamera
import ua.tetherview.app.ptp.Ptp
import ua.tetherview.app.ptp.PtpUsb
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/** Єдина точка доступу до під'єднаної камери, спільна для всіх екранів. */
object CameraHub {
    enum class State { DISCONNECTED, CONNECTING, CONNECTED, ERROR }

    interface Listener {
        fun onCameraState() {}
        fun onLog(line: String) {}
    }

    private const val ACTION_USB_PERMISSION = "ua.tetherview.app.USB_PERMISSION"

    @Volatile var state = State.DISCONNECTED
        private set
    @Volatile var message = ""
        private set
    @Volatile var camera: FujiCamera? = null
        private set
    @Volatile var device: UsbDevice? = null
        private set

    val executor: ExecutorService = Executors.newSingleThreadExecutor()
    private val listeners = CopyOnWriteArrayList<Listener>()
    private val main = Handler(Looper.getMainLooper())
    private val logBuf = StringBuilder()
    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var app: Context? = null
    private var usb: UsbManager? = null

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dev = deviceFrom(intent)
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val manager = usb
                    if (dev != null && manager != null && manager.hasPermission(dev)) {
                        log("Доступ до USB надано")
                        connect(dev)
                    } else {
                        log("Доступ до USB не надано")
                        setState(State.ERROR, "Доступ до USB не надано")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> onDetached(dev)
            }
        }
    }

    fun init(context: Context) {
        if (app != null) return
        val ctx = context.applicationContext
        app = ctx
        usb = ctx.getSystemService(Context.USB_SERVICE) as UsbManager
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            ctx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            ctx.registerReceiver(receiver, filter)
        }
    }

    fun addListener(l: Listener) { listeners.add(l) }
    fun removeListener(l: Listener) { listeners.remove(l) }

    @Suppress("DEPRECATION")
    fun deviceFrom(intent: Intent): UsbDevice? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        else intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)

    fun findCamera(): UsbDevice? {
        val list = usb?.deviceList?.values ?: return null
        return list.firstOrNull { it.vendorId == Ptp.FUJI_VENDOR_ID }
            ?: list.firstOrNull { PtpUsb.hasPtpInterface(it) }
    }

    /** Знаходить камеру й під'єднується до неї; за потреби просить дозвіл на USB. */
    fun ensureConnected(askPermission: Boolean) {
        val manager = usb ?: return
        if (state == State.CONNECTING) return
        if (state == State.CONNECTED && camera != null) return
        val dev = findCamera()
        if (dev == null) {
            if (state != State.ERROR) setState(State.DISCONNECTED, "")
            return
        }
        if (manager.hasPermission(dev)) {
            connect(dev)
        } else if (askPermission) {
            val ctx = app ?: return
            val intent = Intent(ACTION_USB_PERMISSION).setPackage(ctx.packageName)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            manager.requestPermission(dev, PendingIntent.getBroadcast(ctx, 0, intent, flags))
            log("Запит дозволу на USB для ${dev.productName ?: dev.deviceName}")
        }
    }

    fun connect(dev: UsbDevice) {
        val manager = usb ?: return
        synchronized(this) {
            if (state == State.CONNECTING) return
            if (state == State.CONNECTED && camera != null && device?.deviceName == dev.deviceName) return
            state = State.CONNECTING
        }
        setState(State.CONNECTING, "Під'єднання…")
        executor.execute {
            try {
                camera?.close()
                camera = null
                val ptp = PtpUsb.open(manager, dev, CameraHub::log)
                val cam = FujiCamera(ptp, CameraHub::log)
                try {
                    cam.open()
                } catch (e: Exception) {
                    ptp.close()
                    throw e
                }
                camera = cam
                device = dev
                setState(State.CONNECTED, "Під'єднано")
            } catch (e: Exception) {
                log("Помилка під'єднання: ${e.message}")
                camera = null
                device = null
                setState(State.ERROR, e.message ?: e.toString())
            }
        }
    }

    fun onDetached(dev: UsbDevice?) {
        val current = device
        if (current != null && dev != null && current.deviceName != dev.deviceName) return
        val cam = camera
        camera = null
        device = null
        executor.execute { try { cam?.close() } catch (ignored: Exception) {} }
        log("Камеру від'єднано")
        setState(State.DISCONNECTED, "Камеру від'єднано")
    }

    private fun setState(s: State, msg: String) {
        state = s
        message = msg
        main.post { for (l in listeners) l.onCameraState() }
    }

    fun log(text: String) {
        val line = timeFmt.format(Date()) + "  " + text
        Log.d("TetherView", text)
        synchronized(logBuf) {
            logBuf.append(line).append('\n')
            if (logBuf.length > 300_000) logBuf.delete(0, logBuf.length - 200_000)
        }
        main.post { for (l in listeners) l.onLog(line) }
    }

    fun logText(): String = synchronized(logBuf) { logBuf.toString() }
    fun clearLog() { synchronized(logBuf) { logBuf.setLength(0) } }
}
