package ua.tetherview.app.ptp

/**
 * Сесія з камерою Fujifilm та live view через USB.
 *
 * X-T4 не має стандартного режиму вебкамери (UVC). Живе зображення вона віддає через
 * закриті PTP-команди Fuji (саме так працює FUJIFILM X Webcam на комп'ютері).
 * Тут реалізовано відомий спосіб: камеру переводять у режим керування з ПК,
 * запускають InitiateOpenCapture, а потім циклічно читають службовий об'єкт
 * 0x80000001, у якому лежить поточний JPEG-кадр.
 * Якщо на вашій прошивці це не спрацює, екран «Діагностика» допоможе з'ясувати чому.
 */
class FujiCamera(val ptp: PtpUsb, private val log: (String) -> Unit) {
    var info: DeviceInfo? = null
        private set
    @Volatile var liveMethod: String? = null
        private set
    @Volatile var lastFrameError: String = ""
        private set

    enum class Refresh { UNKNOWN, STREAM, REOPEN }

    /** Як оновлюється кадр: камера сама (STREAM) чи після нового InitiateOpenCapture (REOPEN). */
    @Volatile var refresh = Refresh.UNKNOWN
    private var lastHash = 0
    private var sameCount = 0

    private var openCaptureTid: Int? = null
    private var tetherReady = true
    private var previousPriority: Long? = null

    val displayName: String
        get() = info?.model?.takeIf { it.isNotBlank() } ?: "Камера Fujifilm"

    fun open() {
        val st = ptp.deviceStatus()
        log("Стан PTP-пристрою: " + if (st < 0) "не прочитано" else Ptp.responseName(st))
        val drained = ptp.drain()
        if (drained > 0) log("Вичитано $drained байт залишків попередньої сесії")
        val r = try {
            ptp.transaction(Ptp.OC_OPEN_SESSION, intArrayOf(1))
        } catch (e: PtpException) {
            log("OpenSession: ${e.message} — скидаю USB і пробую ще раз")
            ptp.resetDevice()
            Thread.sleep(300)
            ptp.drain()
            ptp.resetTransactionIds()
            ptp.transaction(Ptp.OC_OPEN_SESSION, intArrayOf(1))
        }
        when (r.code) {
            Ptp.RC_OK -> log("PTP-сесію відкрито")
            Ptp.RC_SESSION_ALREADY_OPEN -> log("PTP-сесія вже була відкрита")
            else -> throw PtpException("OpenSession: " + Ptp.responseName(r.code))
        }
        val di = ptp.transaction(Ptp.OC_GET_DEVICE_INFO)
        val data = di.data
        if (!di.ok || data == null) throw PtpException("GetDeviceInfo: " + Ptp.responseName(di.code))
        val parsed = DeviceInfo.parse(data)
        info = parsed
        log("Камера: ${parsed.manufacturer} ${parsed.model}, прошивка ${parsed.deviceVersion}")
    }

    /** Транзакція, яка сама перевідкриває сесію, якщо камера її «забула» (напр. після скидання USB). */
    fun tx(code: Int, params: IntArray = IntArray(0), dataOut: ByteArray? = null): PtpResponse {
        val r = ptp.transaction(code, params, dataOut)
        if (r.code != 0x2003) return r
        log("Камера повідомила SessionNotOpen — відкриваю сесію знову")
        reopenSession()
        return ptp.transaction(code, params, dataOut)
    }

    fun reopenSession() {
        ptp.resetTransactionIds()
        val r = ptp.transaction(Ptp.OC_OPEN_SESSION, intArrayOf(1))
        log("OpenSession → ${Ptp.responseName(r.code)}")
    }

    /** Евристика: у режимі USB TETHER SHOOTING камера дозволяє читати свої налаштування (D0xx/D1xx). */
    fun countReadableProps(): Pair<Int, Int> {
        val props = info?.properties ?: return 0 to 0
        var ok = 0
        for (p in props) if (tx(Ptp.OC_GET_DEVICE_PROP_VALUE, intArrayOf(p)).ok) ok++
        return ok to props.size
    }

    fun supportsOp(op: Int): Boolean = info?.operations?.contains(op) ?: true
    fun supportsProp(prop: Int): Boolean = info?.properties?.contains(prop) ?: false

    fun readPropValue(code: Int): ByteArray? {
        val r = tx(Ptp.OC_GET_DEVICE_PROP_VALUE, intArrayOf(code))
        return if (r.ok) r.data else null
    }

    private fun propDataType(code: Int): Int {
        val r = tx(Ptp.OC_GET_DEVICE_PROP_DESC, intArrayOf(code))
        val d = r.data
        if (!r.ok || d == null || d.size < 4) return 0x0004
        return (d[2].toInt() and 0xFF) or ((d[3].toInt() and 0xFF) shl 8)
    }

    fun setPropAuto(code: Int, value: Long) {
        val size = when (propDataType(code)) {
            0x0001, 0x0002 -> 1
            0x0003, 0x0004 -> 2
            0x0005, 0x0006 -> 4
            0x0007, 0x0008 -> 8
            else -> 2
        }
        val bytes = ByteArray(size) { i -> ((value shr (8 * i)) and 0xFF).toByte() }
        val r = tx(Ptp.OC_SET_DEVICE_PROP_VALUE, intArrayOf(code), bytes)
        log("  SetDevicePropValue ${Ptp.hex4(code)} = $value → ${Ptp.responseName(r.code)}")
        if (!r.ok) throw PtpException("SetDevicePropValue: " + Ptp.responseName(r.code))
    }

    /** Запускає live view і повертає назву способу, який спрацював. */
    fun startLiveView(): String {
        liveMethod = null
        refresh = Refresh.UNKNOWN
        lastHash = 0
        sameCount = 0
        log("Live view: спроба 1 — пряме зчитування кадру")
        if (tryGrab(3, 100) != null) {
            liveMethod = "direct"
            return "direct"
        }

        log("Live view: спроба 2 — керування з ПК + InitiateOpenCapture")
        tetherReady = true
        if (supportsProp(Ptp.FUJI_PRIORITY_MODE)) {
            try {
                previousPriority = readPropValue(Ptp.FUJI_PRIORITY_MODE)?.let { Ptp.leValue(it) }
                setPropAuto(Ptp.FUJI_PRIORITY_MODE, 2)
            } catch (e: Exception) {
                log("  D207: ${e.message}")
                tetherReady = false
            }
        } else {
            log("  Камера не заявляє властивість D207 — пропускаю")
        }
        if (supportsOp(Ptp.OC_INITIATE_OPEN_CAPTURE)) {
            val r = tx(Ptp.OC_INITIATE_OPEN_CAPTURE, intArrayOf(0, 0))
            log("  InitiateOpenCapture → ${Ptp.responseName(r.code)}")
            if (r.ok) openCaptureTid = ptp.lastTid else tetherReady = false
        } else {
            log("  InitiateOpenCapture не підтримується")
        }
        if (tryGrab(25, 150) != null) {
            liveMethod = "open-capture"
            return "open-capture"
        }
        stopLiveView()
        if (!tetherReady) {
            throw PtpException("Камера не дозволяє дистанційне керування — схоже, вона не в режимі USB TETHER SHOOTING. " +
                "Перевірте: SET UP → CONNECTION SETTING → PC CONNECTION MODE.")
        }
        throw PtpException("Камера не віддає кадри live view ($lastFrameError). Відкрийте «Діагностику» і надішліть лог.")
    }

    private fun tryGrab(attempts: Int, delayMs: Long): ByteArray? {
        repeat(attempts) {
            try {
                val f = grabLiveFrame()
                if (f != null) return f
            } catch (e: PtpException) {
                lastFrameError = e.message ?: "помилка USB"
            }
            Thread.sleep(delayMs)
        }
        log("  кадр не отримано: $lastFrameError")
        return null
    }

    /** Один кадр live view (JPEG) або null, якщо камера його не віддала. */
    fun grabLiveFrame(): ByteArray? {
        val r = tx(Ptp.OC_GET_OBJECT, intArrayOf(Ptp.FUJI_LIVEVIEW_HANDLE))
        val d = r.data
        if (!r.ok || d == null) {
            lastFrameError = "GetObject → " + Ptp.responseName(r.code)
            return null
        }
        val off = Ptp.findJpeg(d)
        if (off < 0) {
            lastFrameError = "у даних немає JPEG (${d.size} байт)"
            return null
        }
        return if (off == 0) d else d.copyOfRange(off, d.size)
    }

    private fun restartCapture(): Boolean {
        val tid = openCaptureTid
        if (tid != null) {
            try { tx(Ptp.OC_TERMINATE_OPEN_CAPTURE, intArrayOf(tid)) } catch (ignored: PtpException) {}
            openCaptureTid = null
        }
        val r = tx(Ptp.OC_INITIATE_OPEN_CAPTURE, intArrayOf(0, 0))
        if (!r.ok) {
            lastFrameError = "InitiateOpenCapture → " + Ptp.responseName(r.code)
            return false
        }
        openCaptureTid = ptp.lastTid
        return true
    }

    /** Наступний НОВИЙ кадр live view з автоматичним вибором способу оновлення. */
    fun nextFrame(): ByteArray? {
        if (refresh == Refresh.REOPEN && liveMethod == "open-capture") {
            if (!restartCapture()) return null
        }
        val f = grabLiveFrame() ?: return null
        val h = f.contentHashCode()
        if (refresh == Refresh.UNKNOWN) {
            if (lastHash != 0 && h == lastHash) {
                sameCount++
                if (sameCount >= 3) {
                    refresh = if (liveMethod == "open-capture") Refresh.REOPEN else Refresh.STREAM
                    log("Кадри не оновлюються — перемикаюсь на перезапуск захоплення перед кожним кадром")
                }
            } else if (lastHash != 0) {
                refresh = Refresh.STREAM
                log("Камера оновлює кадри сама — потоковий режим")
            }
        }
        lastHash = h
        return f
    }

    /** Діагностика: скільки різних кадрів і з якою швидкістю дає кожен спосіб. */
    fun benchmark(frames: Int = 15) {
        for (mode in listOf(Refresh.STREAM, Refresh.REOPEN)) {
            refresh = mode
            val hashes = HashSet<Int>()
            var got = 0
            val t0 = android.os.SystemClock.elapsedRealtime()
            repeat(frames) {
                val f = nextFrame()
                if (f != null) { got++; hashes.add(f.contentHashCode()) }
            }
            val ms = android.os.SystemClock.elapsedRealtime() - t0
            log("  ${mode.name}: кадрів $got/$frames, різних ${hashes.size}, ${ms / frames} мс/кадр (≈${if (ms > 0) frames * 1000 / ms else 0} fps)")
        }
        refresh = Refresh.UNKNOWN
    }

    fun stopLiveView() {
        val tid = openCaptureTid
        if (tid != null) {
            try {
                val r = ptp.transaction(Ptp.OC_TERMINATE_OPEN_CAPTURE, intArrayOf(tid))
                log("TerminateOpenCapture → ${Ptp.responseName(r.code)}")
            } catch (ignored: Exception) {}
            openCaptureTid = null
        }
        val prev = previousPriority
        if (prev != null) {
            try { setPropAuto(Ptp.FUJI_PRIORITY_MODE, prev) } catch (ignored: Exception) {}
            previousPriority = null
        }
        liveMethod = null
    }

    fun close() {
        try { stopLiveView() } catch (ignored: Exception) {}
        try { ptp.transaction(Ptp.OC_CLOSE_SESSION, timeoutMs = 1500) } catch (ignored: Exception) {}
        ptp.close()
    }
}
