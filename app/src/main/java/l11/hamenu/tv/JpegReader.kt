package l11.hamenu.tv

import java.io.IOException
import java.io.InputStream

/**
 * Cuts single JPEGs out of a multipart stream by their start/end markers.
 * One growing buffer is reused for all frames; [data] is only valid until the following [next].
 */
class JpegReader(private val input: InputStream, private val maxFrame: Int, initialSize: Int = 64 * 1024) {
    var data = ByteArray(initialSize)
        private set
    var offset = 0
        private set
    var length = 0
        private set
    private var pos = 0
    private var limit = 0

    /** Advances to the next complete frame; false at the end of the stream. */
    fun next(): Boolean {
        var skipped = 0
        var start: Int
        while (true) {
            start = marker(pos, SOI)
            if (start >= 0) break
            // keep the last byte, it may be the first half of a marker
            val keep = if (limit > pos) limit - 1 else pos
            skipped += keep - pos
            if (skipped > maxFrame) throw IOException("JPEG marker not found")
            pos = keep
            if (!fill()) return false
        }
        pos = start
        var searched = 2
        while (true) {
            val end = marker(pos + searched, EOI)
            if (end >= 0) {
                offset = pos
                length = end + 2 - pos
                pos = end + 2
                return true
            }
            searched = maxOf(2, limit - pos - 1)
            if (limit - pos > maxFrame) throw IOException("JPEG frame too large")
            if (!fill()) return false
        }
    }

    private fun marker(from: Int, second: Byte): Int {
        for (i in from until limit - 1) if (data[i] == FF && data[i + 1] == second) return i
        return -1
    }

    /** Reads more bytes behind [limit], moving the unread rest to the front or growing if necessary. */
    private fun fill(): Boolean {
        if (limit == data.size) {
            val rest = limit - pos
            val target = if (rest > data.size / 2) ByteArray(data.size * 2) else data
            System.arraycopy(data, pos, target, 0, rest)
            data = target; pos = 0; limit = rest
        }
        val n = input.read(data, limit, data.size - limit)
        if (n < 0) return false
        limit += n
        return true
    }

    private companion object {
        const val FF = 0xff.toByte()
        const val SOI = 0xd8.toByte()
        const val EOI = 0xd9.toByte()
    }
}
