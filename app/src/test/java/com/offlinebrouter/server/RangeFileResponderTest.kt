package com.offlinebrouter.server

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RangeFileResponderTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parseByteRangeSupportsStandardSuffixAndOpenEndedRanges() {
        assertEquals(
            RangeFileResponder.ByteRange(0, 9),
            RangeFileResponder.parseByteRange("bytes=0-9", 100),
        )
        assertEquals(
            RangeFileResponder.ByteRange(90, 99),
            RangeFileResponder.parseByteRange("bytes=90-", 100),
        )
        assertEquals(
            RangeFileResponder.ByteRange(95, 99),
            RangeFileResponder.parseByteRange("bytes=-5", 100),
        )
        assertEquals(
            RangeFileResponder.ByteRange(0, 99),
            RangeFileResponder.parseByteRange("bytes=-500", 100),
        )
        assertEquals(
            RangeFileResponder.ByteRange(50, 99),
            RangeFileResponder.parseByteRange("bytes=50-500", 100),
        )
    }

    @Test
    fun parseByteRangeRejectsOutOfBoundsAndMalformedValues() {
        assertNull(RangeFileResponder.parseByteRange("bytes=100-105", 100))
        assertNull(RangeFileResponder.parseByteRange("bytes=20-10", 100))
        assertNull(RangeFileResponder.parseByteRange("bytes=0-1,2-3", 100))
        assertNull(RangeFileResponder.parseByteRange("bytes=-0", 100))
        assertNull(RangeFileResponder.parseByteRange("items=0-5", 100))
        assertNull(RangeFileResponder.parseByteRange("bytes=0-0", 0))
    }

    @Test
    fun isSafeFileNameRejectsPathTraversal() {
        assertTrue(RangeFileResponder.isSafeFileName("europe.pmtiles"))
        assertTrue(RangeFileResponder.isSafeFileName("fastbike-verylowtraffic.brf"))
        assertFalse(RangeFileResponder.isSafeFileName(""))
        assertFalse(RangeFileResponder.isSafeFileName(".."))
        assertFalse(RangeFileResponder.isSafeFileName("../secret.pmtiles"))
        assertFalse(RangeFileResponder.isSafeFileName("sub/file.pmtiles"))
        assertFalse(RangeFileResponder.isSafeFileName("sub\\file.pmtiles"))
        assertFalse(RangeFileResponder.isSafeFileName(".hidden"))
    }

    @Test
    fun boundedRafInputStreamReadsExactSliceAndClosesUnderlyingFile() {
        val file = tempFolder.newFile("sample.pmtiles")
        val content = ByteArray(256) { it.toByte() }
        file.writeBytes(content)

        val stream = RangeFileResponder.openBoundedStream(file, offset = 40L, length = 25L)
            as RangeFileResponder.BoundedRafInputStream
        assertFalse(stream.isClosed)

        val actual = stream.use { it.readBytes() }
        assertTrue(stream.isClosed)
        assertArrayEquals(content.copyOfRange(40, 65), actual)
    }
}
