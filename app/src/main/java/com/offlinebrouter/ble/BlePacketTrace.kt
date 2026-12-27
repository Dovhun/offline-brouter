package com.offlinebrouter.ble

/**
 * Pure-JVM bounded ring-buffer hex packet tracer for comparing live BLE sessions
 * against Android btsnoop_hci.log captures in Wireshark.
 */
class BlePacketTrace(
    private val maxEntries: Int = 150,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val startMs = clockMs()
    private val lines = ArrayDeque<String>(maxEntries + 1)

    fun logEvent(message: String) = append("EVT", message)

    fun logTx(bytes: ByteArray) = append("TX", formatHex(bytes))

    fun logRx(bytes: ByteArray) = append("RX", formatHex(bytes))

    fun dump(): String = synchronized(lines) { lines.joinToString("\n") }

    private fun append(tag: String, text: String) {
        val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
        val entry = String.format("+%06dms %-3s %s", elapsed, tag, text)
        synchronized(lines) {
            if (lines.size >= maxEntries) lines.removeFirst()
            lines.addLast(entry)
        }
    }

    companion object {
        private const val HEX = "0123456789ABCDEF"

        fun formatHex(bytes: ByteArray, maxBytes: Int = 48): String {
            val cap = minOf(bytes.size, maxBytes)
            val sb = StringBuilder(cap * 3 + 16)
            sb.append("[len=").append(bytes.size).append("] ")
            for (i in 0 until cap) {
                if (i > 0) sb.append(' ')
                val v = bytes[i].toInt() and 0xFF
                sb.append(HEX[v ushr 4]).append(HEX[v and 0x0F])
            }
            if (bytes.size > cap) sb.append(" ...")
            return sb.toString()
        }
    }
}
