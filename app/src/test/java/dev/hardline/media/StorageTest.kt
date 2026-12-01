package dev.hardline.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageTest {
    private val mb = 1_000_000L

    /** Runs the trimming over files of these sizes, oldest first, and returns the indexes it deleted. */
    private fun trim(sizes: List<Long>, kept: Long, limit: Long, reserve: Long, free: (freed: Long) -> Long?): List<Int> {
        val gone = ArrayList<Int>()
        Storage.trimOldest(sizes.indices.toList(), kept, limit, reserve, { sizes[it] }, { free(gone.sumOf { i -> sizes[i] }) }) { gone.add(it) }
        return gone
    }

    @Test
    fun onlyTheNamesThisAppGivesCountAsRecordings() {
        assertTrue(Storage.isRecording("VID_20261201_202733_995.mp4"))
        assertTrue(Storage.isRecording("MOTION_20261201_202733_995.mp4"))
        assertTrue(Storage.isRecording("VID_20261201_202733_995_USB-Camera.mp4"))
        assertTrue(Storage.isRecording("VID_20261201_202733_995 (1).mp4"))
        val others = listOf(
            "VID_20190701_101500.mp4", "VID_20190701_101500123.mp4", "holiday.mp4", "my VID_20261201_202733_995.mp4",
            "VID_20261201_202733_995.jpg",
        )
        for (name in others) assertFalse(name, Storage.isRecording(name))
    }

    @Test
    fun theOldestGoUntilTheTotalFits() {
        assertEquals(listOf(0, 1), trim(List(3) { 450 * mb }, 100 * mb, 600 * mb, 0) { null })
    }

    @Test
    fun theOldestGoUntilEnoughIsFree() {
        assertEquals(listOf(0), trim(List(3) { 450 * mb }, 100 * mb, 0, 500 * mb) { 100 * mb + it })
    }

    @Test
    fun nothingGoesWhenThereIsRoom() {
        assertEquals(emptyList<Int>(), trim(List(3) { 450 * mb }, 100 * mb, 2_000 * mb, 500 * mb) { 800 * mb })
    }

    @Test
    fun deletingStopsWhenItDoesNotFreeSpace() {
        assertEquals(listOf(0), trim(List(5) { 450 * mb }, 100 * mb, 0, 500 * mb) { 100 * mb })
    }

    @Test
    fun anUnknownAmountOfSpaceIsNoReasonToDelete() {
        assertEquals(emptyList<Int>(), trim(List(5) { 450 * mb }, 100 * mb, 0, 500 * mb) { null })
    }

    @Test
    fun aFileLargerThanTheLimitIsKept() {
        assertEquals(listOf(0), trim(listOf(10 * mb), 3_500 * mb, 1_000 * mb, 0) { null })
    }
}
