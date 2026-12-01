package dev.hardline.media

import dev.hardline.media.Recorder.Companion.Health
import dev.hardline.media.Recorder.Companion.health
import org.junit.Assert.assertEquals
import org.junit.Test

class RecorderTest {
    private val mb = 1_000_000L

    @Test
    fun aFileThatGrowsOnAVolumeWithRoomIsGood() {
        assertEquals(Health.GOOD, health(8_000 * mb, true, 100 * mb, null))
        assertEquals(Health.GOOD, health(8_000 * mb, true, 100 * mb, 98 * mb))
    }

    /** Some providers never tell how much is free. */
    @Test
    fun spaceThatWasNeverKnownIsNoReasonToStop() = assertEquals(Health.GOOD, health(null, false, 100 * mb, null))

    @Test
    fun theFileEndsWhileItsIndexStillFits() = assertEquals(Health.FULL, health(49 * mb, true, 100 * mb, null))

    @Test
    fun aVolumeThatWentAwayHasLostPartOfTheFile() = assertEquals(Health.LOST, health(null, true, 100 * mb, null))

    @Test
    fun aFileThatStoppedGrowingHasLostPartOfItEvenOnAFullVolume() {
        assertEquals(Health.LOST, health(8_000 * mb, true, 100 * mb, 60 * mb))
        assertEquals(Health.LOST, health(10 * mb, true, 100 * mb, 60 * mb))
    }
}
