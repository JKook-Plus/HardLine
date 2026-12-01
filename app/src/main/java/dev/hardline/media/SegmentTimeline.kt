package dev.hardline.media

/** Maps the timestamps of packets to timestamps in one file, leaving out the time spent paused. */
internal class SegmentTimeline {
    private var baseUs = 0L
    private var gapUs = 0L
    private var gapStartUs = 0L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L

    /** A new file starts with the next key frame. A pause that has not ended belongs to the file before it. */
    fun reset() {
        baseUs = 0
        gapUs = 0
        gapStartUs = 0
        lastVideoUs = -1
        lastAudioUs = -1
    }

    /** A packet that arrived while paused. */
    fun pause(ptsUs: Long) {
        if (gapStartUs == 0L) gapStartUs = ptsUs
    }

    /** The key frame that writing starts or goes on with. */
    fun resume(ptsUs: Long) {
        if (lastVideoUs < 0) baseUs = ptsUs else if (gapStartUs != 0L) gapUs += ptsUs - gapStartUs
        gapStartUs = 0
    }

    fun video(ptsUs: Long): Long {
        lastVideoUs = maxOf(ptsUs - baseUs - gapUs, lastVideoUs + 1)
        return lastVideoUs
    }

    /** Negative for sound from before the first frame. */
    fun audio(ptsUs: Long): Long {
        val pts = ptsUs - baseUs - gapUs
        if (pts < 0) return pts
        lastAudioUs = maxOf(pts, lastAudioUs + 1)
        return lastAudioUs
    }
}
