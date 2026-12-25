package me.azraftaohid.miniclient.transfers

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import me.azraftaohid.miniclient.protocol.ArchiveFormat

/**
 * Looks at an archive while it arrives, to find out whether it is complete. miniserve ends an archive that it could not
 * finish like any other download, so nothing else tells (`B-11`, `N-5`).
 */
internal sealed interface ArchiveCheck : Closeable {
    /** Takes the first [count] of the [bytes], which come right after those before. Does not keep the array. */
    fun add(bytes: ByteArray, count: Int)

    /** Whether everything added so far is one complete archive. Ask after the last byte, and before [close]. */
    fun isComplete(): Boolean

    companion object {
        /** Returns null for `.tar`, because a broken one looks like a complete one. */
        fun of(format: ArchiveFormat): ArchiveCheck? = when (format) {
            ArchiveFormat.ZIP -> ZipCheck()
            ArchiveFormat.TAR_GZ -> GzipCheck()
            ArchiveFormat.TAR -> null
        }
    }
}

/**
 * A `.zip` ends with a record that says where its table of contents is. The table must end where that record begins.
 * Otherwise the record belongs to another `.zip` inside a cut-off archive.
 */
private class ZipCheck : ArchiveCheck {
    // Twice as large as needed, so that not every call has to move what is kept.
    private val buffer = ByteArray(2 * MAX_END)
    private var size = 0
    private var total = 0L

    override fun add(bytes: ByteArray, count: Int) {
        val added = minOf(count, MAX_END)
        if (added == MAX_END) {
            size = 0
        } else if (size + added > buffer.size) {
            buffer.copyInto(buffer, 0, size - MAX_END, size)
            size = MAX_END
        }
        bytes.copyInto(buffer, size, count - added, count)
        size += added
        total += count
    }

    override fun isComplete(): Boolean {
        val end = ByteBuffer.wrap(buffer, 0, size).order(ByteOrder.LITTLE_ENDIAN)
        val lastRecord = size - RECORD
        // The archive's comment comes after the record, and can have any length and content.
        return (lastRecord downTo maxOf(0, lastRecord - MAX_COMMENT)).any { isEndRecord(end, it) }
    }

    private fun isEndRecord(end: ByteBuffer, index: Int): Boolean {
        if (end.getInt(index) != RECORD_SIGNATURE) return false
        val comment = end.getShort(index + 20).toInt() and 0xFFFF
        if (index + RECORD + comment != size) return false
        val tableSize = end.getInt(index + 12).toLong() and 0xFFFFFFFF
        val tableStart = end.getInt(index + 16).toLong() and 0xFFFFFFFF
        return tableStart + tableSize == positionOf(index) || hasZip64Record(end, index)
    }

    /**
     * Large archives have another record in front of the usual one, which has no room for their numbers. A third one
     * between them says where it is.
     */
    private fun hasZip64Record(end: ByteBuffer, index: Int): Boolean {
        val locator = index - ZIP64_LOCATOR
        val record = locator - ZIP64_RECORD
        if (record < 0 || end.getInt(locator) != ZIP64_LOCATOR_SIGNATURE) return false
        if (end.getInt(record) != ZIP64_RECORD_SIGNATURE || end.getLong(locator + 8) != positionOf(record)) return false
        val tableSize = end.getLong(record + 40)
        val tableStart = end.getLong(record + 48)
        return tableStart >= 0 && tableSize >= 0 && tableStart + tableSize == positionOf(record)
    }

    /** Where in the archive this index of the [buffer] is. */
    private fun positionOf(index: Int): Long = total - size + index

    override fun close() = Unit

    private companion object {
        const val RECORD_SIGNATURE = 0x06054B50
        const val ZIP64_LOCATOR_SIGNATURE = 0x07064B50
        const val ZIP64_RECORD_SIGNATURE = 0x06064B50

        // Sizes in bytes.
        const val RECORD = 22
        const val MAX_COMMENT = 0xFFFF
        const val ZIP64_LOCATOR = 20
        const val ZIP64_RECORD = 56
        const val MAX_END = ZIP64_RECORD + ZIP64_LOCATOR + RECORD + MAX_COMMENT
    }
}

/**
 * Decompresses a `.tar.gz` and throws the result away. Its last bytes hold the checksum and the size of the content
 * (RFC 1952).
 */
private class GzipCheck : ArchiveCheck {
    /** The parts of a file, in their order. The header has those from [EXTRA_LENGTH] on only if its flags say so. */
    private enum class Part {
        START, EXTRA_LENGTH, EXTRA, NAME, COMMENT, HEADER_CHECKSUM, CONTENT, CHECKSUM_AND_SIZE, BROKEN
    }

    private val inflater = Inflater(true)
    private val decompressed = ByteArray(64 * 1024)
    private val contentChecksum = CRC32()
    private val headerChecksum = CRC32()

    private var part = Part.START

    /** How many bytes of the current part have been read, and their value as a little-endian number. */
    private var position = 0
    private var number = 0L

    private var flags = 0
    private var extraLeft = 0L
    private var isOneComplete = false

    override fun add(bytes: ByteArray, count: Int) {
        var index = 0
        while (index < count && part != Part.BROKEN) {
            if (part == Part.CONTENT) {
                index = decompress(bytes, index, count)
            } else {
                read(bytes[index].toInt() and 0xFF)
                index++
            }
        }
    }

    // A gzip file can consist of several, one after another.
    override fun isComplete(): Boolean = isOneComplete && part == Part.START && position == 0

    /** Returns the index of the first byte that does not belong to the content. */
    private fun decompress(bytes: ByteArray, from: Int, to: Int): Int {
        inflater.setInput(bytes, from, to - from)
        try {
            while (true) {
                val length = inflater.inflate(decompressed)
                contentChecksum.update(decompressed, 0, length)
                if (inflater.finished()) break
                if (length > 0) continue
                if (inflater.needsDictionary()) part = Part.BROKEN
                return to
            }
        } catch (_: DataFormatException) {
            part = Part.BROKEN
            return to
        }
        val next = to - inflater.remaining
        start(Part.CHECKSUM_AND_SIZE)
        return next
    }

    /** Reads one byte of anything but the content. */
    private fun read(byte: Int) {
        if (part < Part.HEADER_CHECKSUM) headerChecksum.update(byte)
        if (position < Long.SIZE_BYTES) number = number or (byte.toLong() shl (Byte.SIZE_BITS * position))
        position++
        when (part) {
            Part.START -> readStart(byte)
            Part.EXTRA_LENGTH -> if (position == 2) {
                extraLeft = number
                if (extraLeft > 0) start(Part.EXTRA) else startNextOfHeader()
            }
            Part.EXTRA -> if (--extraLeft == 0L) startNextOfHeader()
            Part.NAME, Part.COMMENT -> if (byte == 0) startNextOfHeader()
            Part.HEADER_CHECKSUM -> if (position == 2) {
                if (number == headerChecksum.value and 0xFFFF) startNextOfHeader() else part = Part.BROKEN
            }
            Part.CHECKSUM_AND_SIZE -> if (position == 8) {
                // Of a size over 4 GiB, the file holds only the lower half.
                if (number == contentChecksum.value or (inflater.bytesWritten shl 32)) finish() else part = Part.BROKEN
            }
            Part.CONTENT, Part.BROKEN -> error("Not read byte by byte")
        }
    }

    /** Two bytes that every gzip file has, the only compression method, the flags, and six bytes of no interest. */
    private fun readStart(byte: Int) {
        val isValid = when (position) {
            1 -> byte == 0x1F
            2 -> byte == 0x8B
            3 -> byte == 8
            4 -> byte and RESERVED_FLAGS == 0
            else -> true
        }
        if (position == 4) flags = byte
        if (!isValid) part = Part.BROKEN else if (position == 10) startNextOfHeader()
    }

    private fun startNextOfHeader() = start(
        when {
            takeFlag(EXTRA_FLAG) -> Part.EXTRA_LENGTH
            takeFlag(NAME_FLAG) -> Part.NAME
            takeFlag(COMMENT_FLAG) -> Part.COMMENT
            takeFlag(CHECKSUM_FLAG) -> Part.HEADER_CHECKSUM
            else -> Part.CONTENT
        },
    )

    private fun takeFlag(flag: Int): Boolean {
        val isSet = flags and flag != 0
        flags = flags and flag.inv()
        return isSet
    }

    private fun finish() {
        isOneComplete = true
        inflater.reset()
        contentChecksum.reset()
        headerChecksum.reset()
        start(Part.START)
    }

    private fun start(next: Part) {
        part = next
        position = 0
        number = 0
    }

    override fun close() = inflater.end()

    private companion object {
        const val CHECKSUM_FLAG = 0x02
        const val EXTRA_FLAG = 0x04
        const val NAME_FLAG = 0x08
        const val COMMENT_FLAG = 0x10
        const val RESERVED_FLAGS = 0xE0
    }
}
