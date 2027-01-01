package wtf.mahdi.glassesconnect

import org.junit.Assert.assertEquals
import org.junit.Test

/** Watermark rule for slchy-style incremental album sync (MediaSync.nextWatermark). */
class MediaSyncWatermarkTest {
    private fun file(id: String, modified: Long) =
        MediaSync.RemoteFile(id, id, "v1/files/$id", "image/heic", 0, "", 0, modified)

    @Test
    fun allHandledMoveWatermarkToMax() {
        val entries = listOf(file("a", 100), file("b", 300), file("c", 200))
        assertEquals(300L, MediaSync.nextWatermark(entries, emptySet(), 0))
    }

    @Test
    fun failedEntryPullsWatermarkBelowItself() {
        val entries = listOf(file("a", 100), file("b", 300), file("c", 200))
        assertEquals(199L, MediaSync.nextWatermark(entries, setOf("c"), 0))
        assertEquals(99L, MediaSync.nextWatermark(entries, setOf("a"), 0))
    }

    @Test
    fun failedLowestWinsOverHandledMax() {
        val entries = listOf(file("a", 500), file("b", 300))
        assertEquals(299L, MediaSync.nextWatermark(entries, setOf("b"), 400))
    }

    @Test
    fun noStampableEntriesKeepPreviousWatermark() {
        assertEquals(42L, MediaSync.nextWatermark(emptyList(), emptySet(), 42))
        assertEquals(42L, MediaSync.nextWatermark(listOf(file("a", 0)), emptySet(), 42))
    }

    @Test
    fun zeroTimestampEntriesDoNotRaiseWatermark() {
        val entries = listOf(file("a", 0), file("b", 300))
        assertEquals(300L, MediaSync.nextWatermark(entries, emptySet(), 0))
    }
}
