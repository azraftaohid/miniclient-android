package me.azraftaohid.miniclient.transfers

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import me.azraftaohid.miniclient.protocol.ArchiveFormat
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A broken archive arrives like a complete one, so only its content tells (`B-11`, `N-5`). */
class ArchiveCheckTest {

    /** @param chunkSize how many bytes arrive at once. Called for every piece. */
    private fun isComplete(format: ArchiveFormat, archive: ByteArray, chunkSize: () -> Int = { 64 * 1024 }): Boolean =
        requireNotNull(ArchiveCheck.of(format)).use { check ->
            var sent = 0
            while (sent < archive.size) {
                val count = minOf(chunkSize(), archive.size - sent)
                // Like the buffer of a download, this is larger than its content, and used again for something else.
                val buffer = ByteArray(count + 3) { -1 }
                archive.copyInto(buffer, 0, sent, sent + count)
                check.add(buffer, count)
                buffer.fill(-1)
                sent += count
            }
            check.isComplete()
        }

    private fun isCompleteZip(archive: ByteArray) = isComplete(ArchiveFormat.ZIP, archive)
    private fun isCompleteGzip(archive: ByteArray) = isComplete(ArchiveFormat.TAR_GZ, archive)

    private fun zip(files: Map<String, ByteArray>, comment: String? = null, isStored: Boolean = false): ByteArray {
        val bytes = ByteArrayOutputStream()
        ZipOutputStream(bytes).use { zip ->
            comment?.let(zip::setComment)
            for ((name, content) in files) {
                val entry = ZipEntry(name)
                if (isStored) {
                    // miniserve does not compress either.
                    entry.method = ZipEntry.STORED
                    entry.size = content.size.toLong()
                    entry.crc = checksumOf(content)
                }
                zip.putNextEntry(entry)
                zip.write(content)
            }
        }
        return bytes.toByteArray()
    }

    private fun checksumOf(content: ByteArray): Long = CRC32().apply { update(content) }.value

    private fun gzip(content: ByteArray): ByteArray =
        ByteArrayOutputStream().also { bytes -> GZIPOutputStream(bytes).use { it.write(content) } }.toByteArray()

    /** Partly random, so that it does not become very small. */
    private fun content(size: Int, seed: Int = 1): ByteArray =
        Random(seed).nextBytes(size).also { it.fill(7, size / 2, size * 3 / 4) }

    private val smallZip = zip(mapOf("a/b.txt" to content(300), "a/c.txt" to ByteArray(0)))
    private val smallGzip = gzip(content(3_000))

    @Test
    fun `there is no check for tar`() = assertNull(ArchiveCheck.of(ArchiveFormat.TAR))

    @Test
    fun `complete zip files are accepted`() {
        assertTrue(isCompleteZip(smallZip))
        assertTrue(isCompleteZip(zip(mapOf("a" to content(1_000_000)), isStored = true)))
        // An empty folder.
        assertTrue(isCompleteZip(zip(emptyMap())))
        for (comment in listOf("a comment", "PK\u0005\u0006".repeat(50), "x".repeat(0xFFFF))) {
            assertTrue(comment.take(20), isCompleteZip(zip(mapOf("a" to content(10)), comment)))
        }
    }

    @Test
    fun `nothing at all is not an archive`() {
        assertFalse(isCompleteZip(ByteArray(0)))
        assertFalse(isCompleteGzip(ByteArray(0)))
    }

    @Test
    fun `a zip file that is cut off anywhere is refused`() {
        val withComment = zip(mapOf("a" to content(50)), comment = "a comment")
        for (archive in listOf(smallZip, withComment)) {
            for (size in archive.indices) assertFalse("$size", isCompleteZip(archive.copyOf(size)))
        }
    }

    @Test
    fun `a zip file with something behind it is refused`() {
        assertFalse(isCompleteZip(smallZip + 0))
        assertFalse(isCompleteZip(smallZip + ByteArray(200_000)))
    }

    @Test
    fun `the end of a zip file inside the archive is not the end of the archive`() {
        for (inner in listOf(smallZip, zip(emptyMap()), manyFiles)) {
            val files = mapOf("first" to content(100), "inner.zip" to inner, "last" to content(100))
            val outer = zip(files, isStored = true)
            assertTrue(isCompleteZip(outer))
            val end = outer.indexOf(inner) + inner.size
            assertFalse(isCompleteZip(outer.copyOf(end)))
        }
    }

    private fun ByteArray.indexOf(other: ByteArray): Int =
        (0..size - other.size).first { start -> other.indices.all { this[start + it] == other[it] } }

    /** The usual record at the end has no room for so many, so there is another one (ZIP64). */
    private val manyFiles by lazy { zip((1..65_600).associate { "$it" to ByteArray(0) }) }

    @Test
    fun `zip files with very many files are accepted`() {
        assertTrue(isCompleteZip(manyFiles))
        // The record, the one that says where it is, and the usual one.
        for (missing in 1..56 + 20 + 22) {
            assertFalse("$missing", isCompleteZip(manyFiles.copyOf(manyFiles.size - missing)))
        }
        assertFalse(isCompleteZip(manyFiles.copyOf(manyFiles.size / 2)))
        // Without one byte in the middle, the record is not where it should be.
        val middle = manyFiles.size / 2
        assertFalse(isCompleteZip(manyFiles.copyOf(middle) + manyFiles.copyOfRange(middle + 1, manyFiles.size)))
    }

    @Test
    fun `complete gzip files are accepted`() {
        assertTrue(isCompleteGzip(smallGzip))
        assertTrue(isCompleteGzip(gzip(ByteArray(0))))
        // Decompresses to much more than one buffer.
        assertTrue(isCompleteGzip(gzip(ByteArray(5_000_000))))
        assertTrue(isCompleteGzip(gzip(content(1_000_000))))
    }

    @Test
    fun `a gzip file that is cut off anywhere is refused`() {
        // The first ten bytes alone are what miniserve sends if the folder begins with a broken link.
        for (size in smallGzip.indices) assertFalse("$size", isCompleteGzip(smallGzip.copyOf(size)))
    }

    @Test
    fun `a gzip file with a wrong byte is refused`() {
        // The time, the level and the system do not matter, and the content's last byte can have unused bits.
        val meaningful = smallGzip.indices - (4..9) - (smallGzip.size - 9)
        for (index in meaningful) {
            val changed = smallGzip.copyOf().also { it[index] = (it[index].toInt() xor 0x10).toByte() }
            assertFalse("$index", isCompleteGzip(changed))
        }
    }

    @Test
    fun `something else than an archive is refused`() {
        val page = "<!DOCTYPE html><title>Sign in</title>".toByteArray()
        assertFalse(isCompleteZip(page))
        assertFalse(isCompleteGzip(page))
        assertFalse(isCompleteZip(smallGzip))
        assertFalse(isCompleteGzip(smallZip))
        repeat(100) {
            val noise = Random(it).nextBytes(2_000)
            assertFalse("$it", isCompleteZip(noise))
            assertFalse("$it", isCompleteGzip(noise))
        }
    }

    /** A gzip file with a header written by hand (RFC 1952). */
    private fun gzipWithHeader(flags: Int, headerParts: ByteArray, content: ByteArray): ByteArray {
        val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true).apply {
            setInput(content)
            finish()
        }
        val compressed = ByteArray(content.size + 100).let { it.copyOf(deflater.deflate(it)) }
        assertTrue(deflater.finished())
        deflater.end()
        val start = byteArrayOf(0x1F, 0x8B.toByte(), 8, flags.toByte(), 1, 2, 3, 4, 0, 3) + headerParts
        val checksum = if (flags and 2 != 0) littleEndian(checksumOf(start), 2) else ByteArray(0)
        val end = littleEndian(checksumOf(content), 4) + littleEndian(content.size.toLong(), 4)
        return start + checksum + compressed + end
    }

    private fun littleEndian(number: Long, size: Int) = ByteArray(size) { (number shr (8 * it)).toByte() }

    private val extra = littleEndian(300, 2) + ByteArray(300) { it.toByte() }
    private val name = "files.tar".toByteArray() + 0
    private val comment = "a comment".toByteArray() + 0

    @Test
    fun `every optional part of a gzip header is understood`() {
        val text = content(500)
        val everything = gzipWithHeader(0x1F, extra + name + comment, text)
        val headers = listOf(
            gzipWithHeader(0x00, ByteArray(0), text),
            gzipWithHeader(0x01, ByteArray(0), text),
            gzipWithHeader(0x02, ByteArray(0), text),
            gzipWithHeader(0x04, extra, text),
            gzipWithHeader(0x04, littleEndian(0, 2), text),
            gzipWithHeader(0x08, name, text),
            gzipWithHeader(0x10, comment, text),
            everything,
        )
        headers.forEachIndexed { index, archive ->
            assertTrue("$index", isCompleteGzip(archive))
            assertTrue("$index", isComplete(ArchiveFormat.TAR_GZ, archive) { 1 })
        }
        for (size in everything.indices) assertFalse("$size", isCompleteGzip(everything.copyOf(size)))
        // The checksum of the header covers all of it.
        val changed = everything.copyOf().also { it[5] = 9 }
        assertFalse(isCompleteGzip(changed))
        // Nobody knows what these flags mean.
        assertFalse(isCompleteGzip(gzipWithHeader(0x20, ByteArray(0), text)))
    }

    @Test
    fun `a gzip file can have several parts`() {
        val second = gzipWithHeader(0x1F, extra + name + comment, content(700, seed = 2))
        assertTrue(isCompleteGzip(smallGzip + second))
        assertTrue(isCompleteGzip(second + smallGzip + gzip(ByteArray(0))))
        for (size in 1 until second.size) assertFalse("$size", isCompleteGzip(smallGzip + second.copyOf(size)))
        assertFalse(isCompleteGzip(smallGzip + "garbage".toByteArray()))
        assertFalse(isCompleteGzip(smallGzip + 0))
    }

    @Test
    fun `it does not matter in which pieces an archive arrives`() {
        val zip = zip(mapOf("a" to content(200_000), "b" to content(300_000, seed = 2)), isStored = true)
        val gzip = gzip(content(500_000)) + smallGzip
        for ((format, archive) in listOf(ArchiveFormat.ZIP to zip, ArchiveFormat.TAR_GZ to gzip)) {
            for (size in listOf(1, 2, 7, 4_096, 65_536, 65_633, 65_634, 131_266, 1_000_000)) {
                assertTrue("$format $size", isComplete(format, archive) { size })
                assertFalse("$format $size", isComplete(format, archive.copyOf(archive.size - 1)) { size })
            }
            repeat(50) { seed ->
                val random = Random(seed)
                assertTrue("$format $seed", isComplete(format, archive) { random.nextInt(1, 150_000) })
            }
        }
    }
}
