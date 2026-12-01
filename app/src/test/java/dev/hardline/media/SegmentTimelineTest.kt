package dev.hardline.media

import org.junit.Assert.assertEquals
import org.junit.Test

class SegmentTimelineTest {
    private val second = 1_000_000L

    @Test
    fun aPauseIsLeftOut() {
        val t = SegmentTimeline()
        t.resume(10 * second)
        assertEquals(0L, t.video(10 * second))
        t.pause(11 * second)
        t.pause(12 * second)
        t.resume(15 * second)
        assertEquals(1 * second, t.video(15 * second))
        assertEquals(1 * second + 500, t.audio(15 * second + 500))
    }

    @Test
    fun aRecordingStoppedWhilePausedDoesNotShiftTheNextOne() {
        val t = SegmentTimeline()
        t.resume(10 * second)
        t.video(10 * second)
        t.pause(100 * second)
        t.reset()                                       // stop, then start again
        t.resume(200 * second)
        assertEquals(0L, t.video(200 * second))
        assertEquals(33_000L, t.video(200 * second + 33_000))
        assertEquals(33_000L, t.audio(200 * second + 33_000))
    }

    @Test
    fun aPauseBeforeTheFirstFrameDoesNotCount() {
        val t = SegmentTimeline()
        t.pause(100 * second)
        t.resume(108 * second)
        assertEquals(0L, t.video(108 * second))
        assertEquals(33_000L, t.video(108 * second + 33_000))
    }

    @Test
    fun soundFromBeforeTheFirstFrameIsDropped() {
        val t = SegmentTimeline()
        t.resume(10 * second)
        assertEquals(-20_000L, t.audio(10 * second - 20_000))
        assertEquals(1_000L, t.audio(10 * second + 1_000))
    }
}
