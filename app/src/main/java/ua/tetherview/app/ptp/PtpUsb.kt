package ua.tetherview.app.ptp

import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.SystemClock
import java.nio.ByteBuffer
import java.nio.ByteOrder

class PtpException(message: String) : Exception(message)

class PtpResponse(val code: Int, val params: IntArray, val data: ByteArray?) {
    val ok: Boolean get() = code == Ptp.RC_OK
}

/**
 * Транспорт PTP поверх USB (bulk-ендпоінти), реалізований напряму через UsbDeviceConnection,
 * щоб можна було надсилати будь-які, зокрема закриті, команди Fujifilm.
 */
class PtpUsb private constructor(
    private val conn: UsbDeviceConnection,
    private val intf: UsbInterface,
    private val epIn: UsbEndpoint,
    private val epOut: UsbEndpoint,
    private val log: (String) -> Unit,
) {
    private val lock = Any()
    private var nextTid = 0
    @Volatile var lastTid = 0
        private set
    private val chunk = ByteArray(CHUNK)
    private var carry = ByteArray(0)
    @Volatile var closed = false
        private set

    private class Container(val type: Int, val code: Int, val tid: Int, val payload: ByteArray)

    fun transaction(
        code: Int,
        params: IntArray = IntArray(0),
        dataOut: ByteArray? = null,
        timeoutMs: Int = DEFAULT_TIMEOUT,
    ): PtpResponse = synchronized(lock) { doTransaction(code, params, dataOut, timeoutMs) }

    private fun doTransaction(code: Int, params: IntArray, dataOut: ByteArray?, timeoutMs: Int): PtpResponse {
        if (closed) throw PtpException("З'єднання з камерою закрите")
        val tid = nextTid++
        lastTid = tid
        val p = ByteBuffer.allocate(params.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (v in params) p.putInt(v)
        write(Ptp.TYPE_COMMAND, code, tid, p.array())
        if (dataOut != null) write(Ptp.TYPE_DATA, code, tid, dataOut)

        var data: ByteArray? = null
        var guard = 0
        while (guard < 16) {
            val c = readContainer(timeoutMs)
            if (c.type == Ptp.TYPE_EVENT) {
                guard++
                continue
            }
            if (c.tid != tid) {
                log("PTP: пропущено застарілий пакет (tid=${c.tid}, очікувався $tid)")
                guard++
                continue
            }
            when (c.type) {
                Ptp.TYPE_DATA -> data = c.payload
                Ptp.TYPE_RESPONSE -> {
                    val bb = ByteBuffer.wrap(c.payload).order(ByteOrder.LITTLE_ENDIAN)
                    val rp = IntArray(c.payload.size / 4) { bb.int }
                    return PtpResponse(c.code, rp, data)
                }
                else -> guard++
            }
        }
        throw PtpException("Розсинхронізація PTP: камера не надіслала відповідь")
    }

    private fun write(type: Int, code: Int, tid: Int, payload: ByteArray) {
        val total = 12 + payload.size
        val buf = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(total)
        buf.putShort(type.toShort())
        buf.putShort(code.toShort())
        buf.putInt(tid)
        buf.put(payload)
        val arr = buf.array()
        var off = 0
        while (off < arr.size) {
            val len = minOf(OUT_CHUNK, arr.size - off)
            val n = conn.bulkTransfer(epOut, arr, off, len, DEFAULT_TIMEOUT)
            if (n <= 0) {
                log("USB write: результат $n, ${len} байт, пакет ${epOut.maxPacketSize}")
                throw PtpException("Не вдалося надіслати команду камері")
            }
            off += n
        }
        // Пакет кратний розміру USB-пакета завершуємо пакетом нульової довжини.
        if (arr.size % epOut.maxPacketSize == 0) conn.bulkTransfer(epOut, arr, 0, 0, DEFAULT_TIMEOUT)
    }

    private fun readChunk(timeoutMs: Int): Int {
        var zeroReads = 0
        while (true) {
            val t0 = SystemClock.elapsedRealtime()
            val n = conn.bulkTransfer(epIn, chunk, chunk.size, timeoutMs)
            val dt = SystemClock.elapsedRealtime() - t0
            if (n < 0) {
                val kind = if (dt < timeoutMs / 2) "помилка читання USB" else "камера не відповідає (тайм-аут)"
                log("USB read: результат $n за $dt мс, буфер ${chunk.size} байт")
                throw PtpException("$kind, $dt мс")
            }
            if (n > 0) return n
            if (++zeroReads > 4) throw PtpException("Камера надсилає порожні пакети")
        }
    }

    /** PTP «Get Device Status»: код стану камери (0x2001 — готова) або -1. */
    fun deviceStatus(): Int = synchronized(lock) {
        val buf = ByteArray(32)
        val n = conn.controlTransfer(0xA1, 0x67, 0, intf.id, buf, buf.size, 1000)
        if (n < 4) -1 else (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
    }

    /** Вичитує залишки попередніх незавершених передач. */
    fun drain() = synchronized(lock) {
        carry = ByteArray(0)
        var total = 0
        repeat(8) {
            val n = conn.bulkTransfer(epIn, chunk, chunk.size, 50)
            if (n <= 0) return@synchronized total
            total += n
        }
        total
    }

    /** Наступна команда отримає tid 0 — як того вимагає OpenSession. */
    fun resetTransactionIds() = synchronized(lock) { nextTid = 0 }

    private fun readContainer(timeoutMs: Int): Container {
        var head = carry
        carry = ByteArray(0)
        while (head.size < 12) {
            val n = readChunk(timeoutMs)
            head += chunk.copyOf(n)
        }
        val hb = ByteBuffer.wrap(head, 0, 12).order(ByteOrder.LITTLE_ENDIAN)
        val len = hb.int
        val type = hb.short.toInt() and 0xFFFF
        val code = hb.short.toInt() and 0xFFFF
        val tid = hb.int
        if (len < 12 || len > MAX_CONTAINER) {
            throw PtpException("Некоректний PTP-пакет (довжина $len)")
        }
        val out = ByteArray(len)
        var have = minOf(head.size, len)
        System.arraycopy(head, 0, out, 0, have)
        if (head.size > len) carry = head.copyOfRange(len, head.size)
        while (have < len) {
            val n = readChunk(timeoutMs)
            val take = minOf(n, len - have)
            System.arraycopy(chunk, 0, out, have, take)
            have += take
            if (n > take) carry = chunk.copyOfRange(take, n)
        }
        return Container(type, code, tid, out.copyOfRange(12, len))
    }

    /** Класовий запит PTP «Device Reset» — допомагає, якщо камера «зависла» посеред передачі. */
    fun resetDevice(): Boolean = synchronized(lock) {
        carry = ByteArray(0)
        val r = conn.controlTransfer(0x21, 0x66, 0, intf.id, null, 0, 2000)
        r >= 0
    }

    fun close() {
        if (closed) return
        closed = true
        try { conn.releaseInterface(intf) } catch (ignored: Exception) {}
        try { conn.close() } catch (ignored: Exception) {}
    }

    companion object {
        const val DEFAULT_TIMEOUT = 5000
        private const val CHUNK = 16 * 1024
        private const val OUT_CHUNK = 16 * 1024
        private const val MAX_CONTAINER = 64 * 1024 * 1024

        fun hasPtpInterface(device: UsbDevice): Boolean {
            for (i in 0 until device.interfaceCount) {
                if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE) return true
            }
            return false
        }

        fun open(manager: UsbManager, device: UsbDevice, log: (String) -> Unit): PtpUsb {
            val interfaces = (0 until device.interfaceCount).map { device.getInterface(it) }
                .sortedByDescending { it.interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
            var chosen: UsbInterface? = null
            var inEp: UsbEndpoint? = null
            var outEp: UsbEndpoint? = null
            for (itf in interfaces) {
                var i: UsbEndpoint? = null
                var o: UsbEndpoint? = null
                for (e in 0 until itf.endpointCount) {
                    val ep = itf.getEndpoint(e)
                    if (ep.type == UsbConstants.USB_ENDPOINT_XFER_BULK) {
                        if (ep.direction == UsbConstants.USB_DIR_IN) i = ep else o = ep
                    }
                }
                if (i != null && o != null) {
                    chosen = itf; inEp = i; outEp = o
                    break
                }
            }
            if (chosen == null || inEp == null || outEp == null) {
                throw PtpException("Не знайдено PTP-інтерфейсу. Перевірте режим USB на камері.")
            }
            val conn = manager.openDevice(device)
                ?: throw PtpException("Android не дозволив відкрити USB-пристрій")
            if (!conn.claimInterface(chosen, true)) {
                conn.close()
                throw PtpException("Інтерфейс камери зайнятий іншим застосунком")
            }
            val name = device.productName ?: device.deviceName
            log("USB: " + name + String.format(", VID=%04X PID=%04X, клас інтерфейсу %d",
                device.vendorId, device.productId, chosen.interfaceClass))
            log(String.format("USB: bulk IN 0x%02X (%d Б), bulk OUT 0x%02X (%d Б), ендпоінтів %d",
                inEp.address, inEp.maxPacketSize, outEp.address, outEp.maxPacketSize, chosen.endpointCount))
            return PtpUsb(conn, chosen, inEp, outEp, log)
        }
    }
}
