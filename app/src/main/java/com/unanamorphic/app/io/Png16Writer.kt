package com.unanamorphic.app.io

import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/**
 * Minimal PNG writer for TRUE 16-bit RGB stills (bit depth 16, colour type 2).
 * The Android platform Bitmap stack is 8-bit only, so this writes the chunk
 * stream by hand: IHDR / IDAT (zlib via Deflater) / IEND with CRC32 — letting
 * the studio float pipeline deliver genuinely 16-bit files.
 */
object Png16Writer {

    /** rgb16: interleaved RGB, 16-bit samples as little-endian byte pairs. */
    fun write(outputFile: File, rgb16: ByteArray, w: Int, h: Int) {
        require(w > 0 && h > 0) { "bad dimensions" }
        require(rgb16.size >= w.toLong() * h * 6) { "pixel buffer too small" }

        val stride = w * 6 + 1  // +1 filter byte (0 = None) per scanline
        val raw = ByteArray(stride * h)
        var o = 0
        for (y in 0 until h) {
            raw[o++] = 0  // filter type None (16-bit Paeth not worth it here)
            val rowStart = y * w * 6
            for (b in 0 until w * 6 step 2) {
                val lo = rgb16[rowStart + b].toInt() and 0xFF
                val hi = rgb16[rowStart + b + 1].toInt() and 0xFF
                // PNG stores big-endian 16-bit samples; our native buffer is LE.
                raw[o++] = hi.toByte()
                raw[o++] = lo.toByte()
            }
        }

        val deflater = Deflater()
        deflater.setInput(raw)
        deflater.finish()
        val compressed = ByteArray(1 shl 20)
        var idat = ByteArray(0)
        val bag = ByteArrayOutputStreamBag()
        val buf = ByteArray(65536)
        while (!deflater.finished()) {
            val n = deflater.deflate(buf)
            bag.add(buf, n)
        }
        deflater.end()
        idat = bag.toByteArray()

        BufferedOutputStream(FileOutputStream(outputFile)).use { out ->
            out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))

            // IHDR: width, height, bit depth 16, colour type 2 (RGB)
            val ihdr = ByteArray(13)
            putU32(ihdr, 0, w)
            putU32(ihdr, 4, h)
            ihdr[8] = 16   // bit depth
            ihdr[9] = 2    // colour type RGB
            ihdr[10] = 0   // compression
            ihdr[11] = 0   // filter
            ihdr[12] = 0   // interlace
            writeChunk(out, "IHDR", ihdr)
            writeChunk(out, "IDAT", idat)
            writeChunk(out, "IEND", ByteArray(0))
        }
    }

    private class ByteArrayOutputStreamBag {
        private val chunks = ArrayList<ByteArray>()
        private var total = 0
        fun add(buf: ByteArray, n: Int) {
            chunks.add(buf.copyOf(n))
            total += n
        }
        fun toByteArray(): ByteArray {
            val out = ByteArray(total)
            var o = 0
            for (c in chunks) { c.copyInto(out, o); o += c.size }
            return out
        }
    }

    private fun putU32(b: ByteArray, off: Int, v: Int) {
        b[off] = ((v ushr 24) and 0xFF).toByte()
        b[off + 1] = ((v ushr 16) and 0xFF).toByte()
        b[off + 2] = ((v ushr 8) and 0xFF).toByte()
        b[off + 3] = (v and 0xFF).toByte()
    }

    private fun writeChunk(out: java.io.OutputStream, type: String, data: ByteArray) {
        val lenBytes = ByteArray(4)
        putU32(lenBytes, 0, data.size)
        out.write(lenBytes)
        val typeBytes = type.toByteArray(Charsets.US_ASCII)
        out.write(typeBytes)
        out.write(data)
        val crc = CRC32()
        crc.update(typeBytes)
        crc.update(data)
        val crcBytes = ByteArray(4)
        putU32(crcBytes, 0, crc.value.toInt())
        out.write(crcBytes)
    }
}
