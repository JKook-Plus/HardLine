package dev.hardline.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoConfigTest {
    private fun config(codec: VideoCodec = VideoCodec.H264, width: Int = 1280, sps: Int = 0x67) =
        VideoConfig(codec, width, 720, listOf(byteArrayOf(sps.toByte(), 1), byteArrayOf(0x68, 2)), null)

    @Test
    fun theSameStreamGoesOnInTheSameTrack() = assertTrue(config().fits(config()))

    @Test
    fun anotherCodecSizeOrParameterSetDoesNot() {
        assertFalse(config().fits(config(codec = VideoCodec.HEVC)))
        assertFalse(config().fits(config(width = 640)))
        assertFalse(config().fits(config(sps = 0x27)))
    }
}
