package me.azraftaohid.miniclient.transfers

import android.content.ContentResolver
import java.io.FileNotFoundException
import java.io.InputStream
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/** Takes the place of other apps on the phone, which the JVM does not have. */
internal class SourcesInMemory : UploadSources(object : ContentResolver(null) {}) {
    class Source(val name: String?, val size: Long?, val open: () -> InputStream)

    val files = ConcurrentHashMap<String, Source>()

    /** The files that the app may still read after a restart. */
    val kept: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** The addresses that were opened, in their order. */
    val opened: MutableList<String> = Collections.synchronizedList(mutableListOf())

    /** Returns the address of a new file. */
    fun add(name: String?, content: ByteArray): String =
        "content://files/${files.size}".also { files[it] = Source(name, content.size.toLong(), content::inputStream) }

    override fun keepAccess(uri: String) {
        kept += uri
    }

    override fun releaseAccess(uri: String) {
        kept -= uri
    }

    override fun detailsOf(uri: String) = SourceDetails(files[uri]?.name, files[uri]?.size)

    override fun open(uri: String): InputStream {
        opened += uri
        return (files[uri] ?: throw FileNotFoundException(uri)).open()
    }
}

/** [size] zeros that need no memory. */
internal class Zeros(private var size: Long) : InputStream() {
    override fun read(): Int = if (size == 0L) -1 else 0.also { size-- }

    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (size == 0L) return -1
        val count = minOf(len.toLong(), size).toInt()
        b.fill(0, off, off + count)
        size -= count
        return count
    }
}
