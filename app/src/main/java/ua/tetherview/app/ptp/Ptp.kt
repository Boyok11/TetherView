package ua.tetherview.app.ptp

/** Константи PTP (ISO 15740) та відомі розширення Fujifilm. */
object Ptp {
    const val TYPE_COMMAND = 1
    const val TYPE_DATA = 2
    const val TYPE_RESPONSE = 3
    const val TYPE_EVENT = 4

    const val OC_GET_DEVICE_INFO = 0x1001
    const val OC_OPEN_SESSION = 0x1002
    const val OC_CLOSE_SESSION = 0x1003
    const val OC_GET_STORAGE_IDS = 0x1004
    const val OC_GET_OBJECT_HANDLES = 0x1007
    const val OC_GET_OBJECT_INFO = 0x1008
    const val OC_GET_OBJECT = 0x1009
    const val OC_INITIATE_CAPTURE = 0x100E
    const val OC_GET_DEVICE_PROP_DESC = 0x1014
    const val OC_GET_DEVICE_PROP_VALUE = 0x1015
    const val OC_SET_DEVICE_PROP_VALUE = 0x1016
    const val OC_TERMINATE_OPEN_CAPTURE = 0x1018
    const val OC_INITIATE_OPEN_CAPTURE = 0x101C

    const val RC_OK = 0x2001
    const val RC_DEVICE_BUSY = 0x2019
    const val RC_SESSION_ALREADY_OPEN = 0x201E

    /** Fujifilm: режим пріоритету керування (1 — камера, 2 — ПК/USB). */
    const val FUJI_PRIORITY_MODE = 0xD207

    /** Fujifilm: службовий об'єкт, у якому камера віддає поточний кадр live view. */
    const val FUJI_LIVEVIEW_HANDLE = 0x80000001.toInt()

    const val FUJI_VENDOR_ID = 0x04CB

    private val responseNames = mapOf(
        0x2001 to "OK", 0x2002 to "GeneralError", 0x2003 to "SessionNotOpen",
        0x2004 to "InvalidTransactionID", 0x2005 to "OperationNotSupported",
        0x2006 to "ParameterNotSupported", 0x2007 to "IncompleteTransfer",
        0x2008 to "InvalidStorageID", 0x2009 to "InvalidObjectHandle",
        0x200A to "DevicePropNotSupported", 0x200B to "InvalidObjectFormatCode",
        0x200F to "AccessDenied", 0x2013 to "StoreNotAvailable",
        0x2018 to "CaptureAlreadyTerminated", 0x2019 to "DeviceBusy",
        0x201B to "InvalidDevicePropFormat", 0x201C to "InvalidDevicePropValue",
        0x201D to "InvalidParameter", 0x201E to "SessionAlreadyOpen",
        0x201F to "TransactionCancelled",
    )

    private val opNames = mapOf(
        0x1001 to "GetDeviceInfo", 0x1002 to "OpenSession", 0x1003 to "CloseSession",
        0x1004 to "GetStorageIDs", 0x1005 to "GetStorageInfo", 0x1006 to "GetNumObjects",
        0x1007 to "GetObjectHandles", 0x1008 to "GetObjectInfo", 0x1009 to "GetObject",
        0x100A to "GetThumb", 0x100B to "DeleteObject", 0x100C to "SendObjectInfo",
        0x100D to "SendObject", 0x100E to "InitiateCapture", 0x1014 to "GetDevicePropDesc",
        0x1015 to "GetDevicePropValue", 0x1016 to "SetDevicePropValue",
        0x1018 to "TerminateOpenCapture", 0x101B to "GetPartialObject",
        0x101C to "InitiateOpenCapture",
    )

    fun responseName(code: Int): String = responseNames[code] ?: "0x" + hex4(code)
    fun opName(code: Int): String? = opNames[code]
    fun hex4(v: Int): String = String.format("%04X", v and 0xFFFF)

    fun hexDump(data: ByteArray?, max: Int = 64): String {
        if (data == null) return "—"
        val n = minOf(max, data.size)
        val sb = StringBuilder()
        for (i in 0 until n) {
            if (i > 0) sb.append(' ')
            sb.append(String.format("%02X", data[i].toInt() and 0xFF))
        }
        if (data.size > n) sb.append(" … (").append(data.size).append(" байт)")
        return sb.toString()
    }

    fun leValue(data: ByteArray?): Long {
        if (data == null) return 0
        var v = 0L
        for (i in 0 until minOf(8, data.size)) v = v or ((data[i].toLong() and 0xFF) shl (8 * i))
        return v
    }

    /** Повертає зсув початку JPEG (FF D8 FF) або -1. */
    fun findJpeg(d: ByteArray): Int {
        val limit = minOf(d.size - 2, 65536)
        for (i in 0 until limit) {
            if (d[i] == 0xFF.toByte() && d[i + 1] == 0xD8.toByte() && d[i + 2] == 0xFF.toByte()) return i
        }
        return -1
    }
}
