package l11.hamenu.tv

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import kotlin.random.Random

class JpegReaderTest {
    private fun frame(size: Int, seed: Int): ByteArray {
        val body = Random(seed).nextBytes(size).map { if (it == 0xff.toByte()) 0 else it }.toByteArray()
        return byteArrayOf(-1, 0xd8.toByte()) + body + byteArrayOf(-1, 0xd9.toByte())
    }

    /** Delivers at most [chunk] bytes per read, so markers get split across reads. */
    private class Slow(data: ByteArray, val chunk: Int) : InputStream() {
        val inner = ByteArrayInputStream(data)
        override fun read() = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int) = inner.read(b, off, minOf(len, chunk))
    }

    @Test fun findsAllFramesForAnyChunking() {
        val frames = listOf(0, 5, 300, 40, 1000, 7).mapIndexed { i, n -> frame(n, i) }
        val stream = frames.fold(ByteArray(0)) { all, f -> all + "\r\n--frame\r\nContent-Length: ${f.size}\r\n\r\n".toByteArray() + f }
        for (chunk in listOf(1, 2, 3, 7, 64, 5000)) {
            val reader = JpegReader(Slow(stream, chunk), 2000, 16)
            for (f in frames) {
                assertTrue("chunk $chunk", reader.next())
                assertArrayEquals("chunk $chunk", f, reader.data.copyOfRange(reader.offset, reader.offset + reader.length))
            }
            assertFalse(reader.next())
        }
    }

    @Test fun rejectsEndlessData() {
        assertThrows(IOException::class.java) { JpegReader(ByteArrayInputStream(ByteArray(5000)), 1000, 16).next() }
        assertThrows(IOException::class.java) { JpegReader(ByteArrayInputStream(frame(5000, 1)), 1000, 16).next() }
        assertEquals(false, JpegReader(ByteArrayInputStream(frame(50, 1).copyOf(30)), 1000, 16).next())
    }
}
