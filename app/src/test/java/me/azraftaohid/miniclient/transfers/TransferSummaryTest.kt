package me.azraftaohid.miniclient.transfers

import me.azraftaohid.miniclient.core.RemotePath
import org.junit.Assert.assertEquals
import org.junit.Test

/** The text of the notification (`R-21`). */
class TransferSummaryTest {

    private fun item(
        id: String,
        state: TransferState = TransferState.RUNNING,
        kind: TransferKind = TransferKind.DOWNLOAD_FILE,
    ) = TransferItem(id, "a", RemotePath.ROOT, kind, "$id.bin", state)

    private fun progress(bytes: Long, total: Long?, speed: Long = MIB) = TransferProgress(bytes, total, speed)

    private fun summary(items: List<TransferItem>, vararg progress: Pair<String, TransferProgress>) =
        TransferSummary.of(items, mapOf(*progress))

    @Test
    fun `a single transfer is called by its name`() {
        assertEquals(
            TransferSummary("Downloading a.bin", "1.0 MiB of 4.0 MiB • 1.0 MiB/s", 25),
            summary(listOf(item("a")), "a" to progress(MIB, 4 * MIB)),
        )
        assertEquals("Uploading a.bin", summary(listOf(item("a", kind = TransferKind.UPLOAD))).title)
    }

    @Test
    fun `several transfers are added up, and those that wait for something do not count`() {
        val items = listOf(
            item("a"), item("b"), item("c", TransferState.QUEUED), item("d", TransferState.PAUSED),
            item("e", TransferState.COMPLETED), item("f", TransferState.NEEDS_DECISION),
        )
        assertEquals(
            TransferSummary("3 transfers", "3.0 MiB of 6.0 MiB • 2.0 MiB/s", 50),
            summary(items, "a" to progress(MIB, 2 * MIB), "b" to progress(2 * MIB, 4 * MIB)),
        )
    }

    @Test
    fun `without a size there is no percentage`() {
        val items = listOf(item("a"), item("b", kind = TransferKind.DOWNLOAD_ZIP))
        assertEquals(
            TransferSummary("2 transfers", "3.0 MiB • 2.0 MiB/s", null),
            summary(items, "a" to progress(MIB, 2 * MIB), "b" to progress(2 * MIB, null)),
        )
        assertEquals(null, summary(listOf(item("a")), "a" to progress(0, 0)).percent)
        assertEquals(TransferSummary("Downloading a.bin", null, null), summary(listOf(item("a"))))
        assertEquals(TransferSummary("Transferring files", null, null), summary(emptyList()))
    }

    @Test
    fun `calculating a hash has no speed`() {
        val hashing = item("a", TransferState.HASHING, TransferKind.UPLOAD)
        assertEquals(
            TransferSummary("Uploading a.bin", "1.0 MiB of 2.0 MiB • Preparing", 50),
            summary(listOf(hashing), "a" to progress(MIB, 2 * MIB, speed = 500 * MIB)),
        )
    }

    private companion object {
        const val MIB = 1024L * 1024
    }
}
