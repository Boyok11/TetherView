package ua.tetherview.app.ptp

/** Безпечне читання little-endian даних PTP: за межами масиву повертає нулі. */
class ByteReader(private val b: ByteArray, var pos: Int = 0) {
    fun u8(): Int = if (pos < b.size) b[pos++].toInt() and 0xFF else { pos++; 0 }
    fun u16(): Int = u8() or (u8() shl 8)
    fun u32(): Long = u16().toLong() or (u16().toLong() shl 16)

    fun u16Array(): List<Int> {
        val n = u32().toInt()
        if (n < 0 || n > 4096) return emptyList()
        return List(n) { u16() }
    }

    fun string(): String {
        val n = u8()
        if (n == 0) return ""
        val sb = StringBuilder()
        repeat(n) {
            val c = u16()
            if (c != 0) sb.append(c.toChar())
        }
        return sb.toString()
    }
}

class DeviceInfo(
    val standardVersion: Int,
    val vendorExtId: Long,
    val vendorExtVersion: Int,
    val vendorExtDesc: String,
    val functionalMode: Int,
    val operations: List<Int>,
    val events: List<Int>,
    val properties: List<Int>,
    val captureFormats: List<Int>,
    val imageFormats: List<Int>,
    val manufacturer: String,
    val model: String,
    val deviceVersion: String,
    val serial: String,
) {
    companion object {
        fun parse(data: ByteArray): DeviceInfo {
            val r = ByteReader(data)
            return DeviceInfo(
                standardVersion = r.u16(),
                vendorExtId = r.u32(),
                vendorExtVersion = r.u16(),
                vendorExtDesc = r.string(),
                functionalMode = r.u16(),
                operations = r.u16Array(),
                events = r.u16Array(),
                properties = r.u16Array(),
                captureFormats = r.u16Array(),
                imageFormats = r.u16Array(),
                manufacturer = r.string(),
                model = r.string(),
                deviceVersion = r.string(),
                serial = r.string(),
            )
        }
    }
}
