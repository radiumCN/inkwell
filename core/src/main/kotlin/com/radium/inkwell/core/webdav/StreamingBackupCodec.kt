package com.radium.inkwell.core.webdav

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPOutputStream

/** Raised when a backup payload exceeds its uncompressed or compressed format limit. */
class BackupLimitExceededException(message: String) : IllegalArgumentException(message)

/** Raised when a remote backup stream exceeds its bounded transfer limit. */
class BackupStreamLimitExceededException(message: String) : IOException(message)

private const val MAX_CAUSE_DEPTH = 8

fun Throwable.containsOutOfMemoryError(): Boolean {
    var current: Throwable? = this
    repeat(MAX_CAUSE_DEPTH) {
        if (current is OutOfMemoryError) return true
        current = current?.cause?.takeUnless { it === current }
    }
    return false
}

fun Throwable.isBackupLimitExceeded(): Boolean {
    var current: Throwable? = this
    repeat(MAX_CAUSE_DEPTH) {
        if (current is BackupLimitExceededException || current is BackupStreamLimitExceededException) {
            return true
        }
        current = current?.cause?.takeUnless { it === current }
    }
    return false
}

/** Reads at most [limit] bytes and rejects a response that continues beyond it. */
internal class LimitedBackupInputStream(
    private val delegate: InputStream,
    private val limit: Int,
    private val message: String,
    private val throwIllegalArgument: Boolean = false,
) : InputStream() {
    private var read = 0L
    private var exceeded = false

    override fun read(): Int {
        if (exceeded) throw limitError()
        val value = delegate.read()
        if (value >= 0) add(1)
        return value
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        if (exceeded) throw limitError()
        val count = delegate.read(bytes, offset, length)
        if (count > 0) add(count)
        return count
    }

    override fun skip(length: Long): Long {
        if (exceeded) throw limitError()
        val skipped = delegate.skip(length)
        if (skipped > 0) add(skipped)
        return skipped
    }

    override fun available(): Int = delegate.available()

    override fun close() = Unit

    private fun add(count: Int) {
        add(count.toLong())
    }

    private fun add(count: Long) {
        if (count < 0 || read + count > limit) {
            exceeded = true
            throw limitError()
        }
        read += count
    }

    private fun limitError(): Throwable =
        if (throwIllegalArgument) BackupLimitExceededException(message)
        else BackupStreamLimitExceededException(message)
}

/**
 * Validates strict RFC 3629 UTF-8 across arbitrary read chunk boundaries without buffering
 * the stream, preserving `decodeToString(throwOnInvalidSequence = true)` semantics.
 */
internal class Utf8ValidatingInputStream(
    private val delegate: InputStream,
) : InputStream() {
    private var remaining = 0
    private var minNext = 0x80
    private var maxNext = 0xBF

    override fun read(): Int {
        val value = delegate.read()
        if (value < 0) {
            if (remaining != 0) throw CharacterCodingException()
            return -1
        }
        validateByte(value)
        return value
    }

    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        val count = delegate.read(bytes, offset, length)
        if (count < 0) {
            if (remaining != 0) throw CharacterCodingException()
            return -1
        }
        for (i in offset until offset + count) {
            validateByte(bytes[i].toInt() and 0xFF)
        }
        return count
    }

    override fun available(): Int = delegate.available()

    override fun close() = Unit

    private fun validateByte(b: Int) {
        if (remaining == 0) {
            when {
                b <= 0x7F -> Unit
                b in 0xC2..0xDF -> {
                    remaining = 1
                    minNext = 0x80
                    maxNext = 0xBF
                }
                b == 0xE0 -> {
                    remaining = 2
                    minNext = 0xA0
                    maxNext = 0xBF
                }
                b in 0xE1..0xEC || b in 0xEE..0xEF -> {
                    remaining = 2
                    minNext = 0x80
                    maxNext = 0xBF
                }
                b == 0xED -> {
                    remaining = 2
                    minNext = 0x80
                    maxNext = 0x9F
                }
                b == 0xF0 -> {
                    remaining = 3
                    minNext = 0x90
                    maxNext = 0xBF
                }
                b in 0xF1..0xF3 -> {
                    remaining = 3
                    minNext = 0x80
                    maxNext = 0xBF
                }
                b == 0xF4 -> {
                    remaining = 3
                    minNext = 0x80
                    maxNext = 0x8F
                }
                else -> throw CharacterCodingException()
            }
        } else {
            if (b < minNext || b > maxNext) throw CharacterCodingException()
            remaining--
            minNext = 0x80
            maxNext = 0xBF
        }
    }
}

internal fun InputStream.drainBackupStream() {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    while (true) {
        if (read(buffer) < 0) return
    }
}

internal fun InputStream.contentEquals(expected: ByteArray): Boolean {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var offset = 0
    while (true) {
        val count = read(buffer)
        if (count < 0) return offset == expected.size
        if (offset + count > expected.size) return false
        for (index in 0 until count) {
            if (buffer[index] != expected[offset + index]) return false
        }
        offset += count
    }
}

/** Counts one side of a gzip stream and rejects writes beyond the format limit. */
internal class LimitedBackupOutputStream(
    private val delegate: OutputStream,
    private val limit: Int,
    private val message: String,
) : OutputStream() {
    private var written = 0L

    override fun write(value: Int) {
        checkCapacity(1)
        delegate.write(value)
        written++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
        checkCapacity(length)
        delegate.write(bytes, offset, length)
        written += length
    }

    override fun flush() = delegate.flush()

    // GZIPOutputStream owns the lifecycle. Closing this wrapper must not close the result buffer.
    override fun close() = Unit

    private fun checkCapacity(length: Int) {
        if (length < 0 || written + length > limit) throw BackupLimitExceededException(message)
    }
}

/**
 * Buffers compressed output in fixed-size chunks to avoid ByteArrayOutputStream's geometric
 * doubling spike (which holds old + 2x new contiguous arrays simultaneously).
 */
private class ChunkedByteOutputStream(
    private val chunkSize: Int = 64 * 1024,
) : OutputStream() {
    private val chunks = ArrayList<ByteArray>()
    private var current: ByteArray? = null
    private var offset = 0
    private var total = 0

    override fun write(value: Int) {
        val buf = ensureChunk()
        buf[offset++] = value.toByte()
        total++
    }

    override fun write(bytes: ByteArray, off: Int, len: Int) {
        if (len <= 0) return
        var srcOff = off
        var remaining = len
        while (remaining > 0) {
            val buf = ensureChunk()
            val copy = minOf(remaining, buf.size - offset)
            bytes.copyInto(buf, offset, srcOff, srcOff + copy)
            offset += copy
            srcOff += copy
            remaining -= copy
            total += copy
        }
    }

    private fun ensureChunk(): ByteArray {
        val existing = current
        if (existing != null && offset < existing.size) return existing
        val fresh = ByteArray(chunkSize)
        chunks.add(fresh)
        current = fresh
        offset = 0
        return fresh
    }

    fun toByteArray(): ByteArray {
        if (total == 0) return ByteArray(0)
        if (chunks.size == 1 && offset == chunks[0].size) {
            val single = chunks[0]
            chunks.clear()
            current = null
            return single
        }
        val result = ByteArray(total)
        var dst = 0
        val lastIndex = chunks.lastIndex
        current = null
        for (i in 0..lastIndex) {
            val chunk = chunks[i]
            val count = if (i == lastIndex) offset else chunk.size
            chunk.copyInto(result, dst, 0, count)
            chunks[i] = EMPTY
            dst += count
        }
        chunks.clear()
        return result
    }

    private companion object {
        val EMPTY = ByteArray(0)
    }
}

internal fun encodeBackupGzip(
    rawLimit: Int,
    rawLimitMessage: String,
    compressedLimit: Int,
    compressedLimitMessage: String,
    writeJson: (OutputStream) -> Unit,
): ByteArray {
    val compressed = ChunkedByteOutputStream()
    val compressedLimited = LimitedBackupOutputStream(compressed, compressedLimit, compressedLimitMessage)
    GZIPOutputStream(compressedLimited).use { gzip ->
        writeJson(LimitedBackupOutputStream(gzip, rawLimit, rawLimitMessage))
    }
    return compressed.toByteArray()
}
