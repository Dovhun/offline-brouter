package com.offlinebrouter.storage

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPInputStream

internal fun readGzipBounded(data: ByteArray, maxBytes: Int): ByteArray {
    require(maxBytes >= 0) { "maxBytes must be non-negative" }
    return GZIPInputStream(ByteArrayInputStream(data)).use { gis ->
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0L
        while (true) {
            val n = gis.read(buf)
            if (n < 0) break
            total += n
            require(total <= maxBytes.toLong()) {
                "GZIP decompressed payload exceeds limit of $maxBytes bytes"
            }
            out.write(buf, 0, n)
        }
        out.toByteArray()
    }
}
