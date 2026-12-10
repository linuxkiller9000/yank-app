package com.linuxkiller9000.yank

import java.io.BufferedOutputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.util.zip.Inflater
import java.util.zip.InflaterInputStream

/**
 * Applies a binary delta to the APK that is already installed.
 *
 * The patch format is bsdiff4's algorithm (BSD-3-Clause, Colin Percival) with the
 * three blocks deflated with zlib instead of bzip2, because Android ships zlib and
 * not bzip2. Header:
 *
 *   "YANKP1"          6 bytes
 *   newSize           8 bytes, little endian unsigned
 *   ctrlRawLen        4 bytes  } uncompressed lengths of the three blocks
 *   diffRawLen        4 bytes  }
 *   extraRawLen       4 bytes  }
 *   ctrlCompLen       4 bytes  } compressed lengths, in file order
 *   diffCompLen       4 bytes  }
 *   extraCompLen      4 bytes  }
 *   ctrl | diff | extra        zlib streams
 *
 * The control block is a sequence of (diffLen, extraLen, seek) triples encoded in
 * bsdiff's sign-magnitude 64-bit form: the low 7 bits of the last byte hold the
 * sign, the remaining 63 bits are the magnitude, little endian.
 *
 * Nothing here trusts the patch: every length is checked against the declared
 * sizes, and a truncated or oversized patch throws instead of writing a file that
 * would only fail later at install time.
 */
object Patcher {

    private val MAGIC = byteArrayOf('Y'.code.toByte(), 'A'.code.toByte(), 'N'.code.toByte(), 'K'.code.toByte(), 'P'.code.toByte(), '1'.code.toByte())
    private const val HEADER = 38
    private const val MAX_NEW_SIZE = 512L * 1024 * 1024

    class PatchException(message: String) : Exception(message)

    data class Result(val bytes: Long)

    /** Apply [patch] to [old] and write the new file to [out]. [out] is replaced. */
    fun apply(old: File, patch: File, out: File): Result {
        if (!old.isFile) throw PatchException("The installed app file is missing.")
        if (!patch.isFile || patch.length() < HEADER) throw PatchException("The patch is empty or truncated.")
        val raw = patch.readBytes()
        for (i in MAGIC.indices) if (raw[i] != MAGIC[i]) throw PatchException("That is not a Yank delta patch.")

        val newSize = u64(raw, 6)
        if (newSize <= 0 || newSize > MAX_NEW_SIZE) throw PatchException("The patch declares an impossible size.")
        val ctrlRawLen = u32(raw, 14)
        val diffRawLen = u32(raw, 18)
        val extraRawLen = u32(raw, 22)
        val ctrlCompLen = u32(raw, 26)
        val diffCompLen = u32(raw, 30)
        val extraCompLen = u32(raw, 34)
        if (ctrlRawLen % 24 != 0) throw PatchException("The patch control block is malformed.")
        val totalComp = ctrlCompLen.toLong() + diffCompLen + extraCompLen
        if (HEADER + totalComp != raw.size.toLong()) throw PatchException("The patch is the wrong size for its header.")
        if (diffRawLen.toLong() + extraRawLen != newSize) throw PatchException("The patch sizes do not add up.")

        var off = HEADER
        val ctrlComp = raw.copyOfRange(off, off + ctrlCompLen); off += ctrlCompLen
        val diffComp = raw.copyOfRange(off, off + diffCompLen); off += diffCompLen
        val extraComp = raw.copyOfRange(off, off + extraCompLen)

        val ctrl = inflate(ctrlComp, ctrlRawLen)
        if (ctrl.size != ctrlRawLen) throw PatchException("The patch control block did not decompress.")

        val tmp = File(out.parentFile, out.name + ".part")
        tmp.parentFile?.mkdirs()
        RandomAccessFile(old, "r").use { src ->
            val diffIn = InflaterInputStream(ByteArrayInputStream(diffComp))
            val extraIn = InflaterInputStream(ByteArrayInputStream(extraComp))
            BufferedOutputStream(FileOutputStream(tmp), 64 * 1024).use { dst ->
                val oldBuf = ByteArray(64 * 1024)
                val diffBuf = ByteArray(64 * 1024)
                val extraBuf = ByteArray(64 * 1024)
                var newPos = 0L
                var oldPos = 0L
                var ctrlPos = 0
                var diffLeft = diffRawLen.toLong()
                var extraLeft = extraRawLen.toLong()

                while (newPos < newSize) {
                    if (ctrlPos + 24 > ctrl.size) throw PatchException("The patch control block ended early.")
                    val x = offTin(ctrl, ctrlPos)
                    val y = offTin(ctrl, ctrlPos + 8)
                    val z = offTin(ctrl, ctrlPos + 16)
                    ctrlPos += 24
                    if (x < 0 || y < 0) throw PatchException("The patch has a negative length.")
                    if (newPos + x + y > newSize) throw PatchException("The patch writes past the end of the file.")
                    if (x > diffLeft || y > extraLeft) throw PatchException("The patch runs out of data.")

                    var done = 0L
                    while (done < x) {
                        val chunk = minOf(x - done, oldBuf.size.toLong()).toInt()
                        // Bytes past the end of the old file count as zero, as bspatch does.
                        var got = 0
                        if (oldPos + done < old.length()) {
                            src.seek(oldPos + done)
                            val want = minOf(chunk.toLong(), old.length() - (oldPos + done)).toInt()
                            got = src.read(oldBuf, 0, want)
                            if (got < 0) got = 0
                        }
                        readFully(diffIn, diffBuf, chunk)
                        for (i in 0 until chunk) {
                            val base = if (i < got) oldBuf[i].toInt() else 0
                            dst.write((diffBuf[i].toInt() + base) and 0xff)
                        }
                        done += chunk
                    }
                    newPos += x
                    oldPos += x
                    diffLeft -= x

                    var edone = 0L
                    while (edone < y) {
                        val chunk = minOf(y - edone, extraBuf.size.toLong()).toInt()
                        readFully(extraIn, extraBuf, chunk)
                        dst.write(extraBuf, 0, chunk)
                        edone += chunk
                    }
                    newPos += y
                    extraLeft -= y

                    oldPos += z
                }
                dst.flush()
            }
        }

        val produced = tmp.length()
        if (produced != newSize) {
            tmp.delete()
            throw PatchException("The rebuilt file is the wrong size ($produced bytes, expected $newSize).")
        }
        if (!tmp.renameTo(out)) {
            out.delete()
            if (!tmp.renameTo(out)) {
                tmp.delete()
                throw PatchException("Could not write the rebuilt file.")
            }
        }
        return Result(produced)
    }

    private fun readFully(stream: java.io.InputStream, buf: ByteArray, len: Int) {
        var read = 0
        while (read < len) {
            val n = stream.read(buf, read, len - read)
            if (n < 0) throw PatchException("The patch data ended early.")
            read += n
        }
    }

    private fun inflate(data: ByteArray, expected: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(data)
            val out = ByteArray(expected)
            var written = 0
            while (written < expected && !inflater.finished()) {
                val n = inflater.inflate(out, written, expected - written)
                if (n == 0) {
                    if (inflater.needsInput() || inflater.needsDictionary()) break
                }
                written += n
            }
            return if (written == expected) out else out.copyOf(written)
        } finally {
            inflater.end()
        }
    }

    private fun u32(b: ByteArray, at: Int): Int {
        return (b[at].toInt() and 0xff) or
            ((b[at + 1].toInt() and 0xff) shl 8) or
            ((b[at + 2].toInt() and 0xff) shl 16) or
            ((b[at + 3].toInt() and 0xff) shl 24)
    }

    private fun u64(b: ByteArray, at: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (b[at + i].toLong() and 0xff)
        return v
    }

    /** bsdiff's 64-bit sign-magnitude integer. */
    fun offTin(b: ByteArray, at: Int): Long {
        var y = (b[at + 7].toInt() and 0x7f).toLong()
        for (i in 6 downTo 0) y = (y shl 8) + (b[at + i].toLong() and 0xff)
        return if ((b[at + 7].toInt() and 0x80) != 0) -y else y
    }
}
