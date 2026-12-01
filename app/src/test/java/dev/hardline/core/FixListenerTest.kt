package dev.hardline.core

import org.junit.Assert.assertTrue
import org.junit.Test

class FixListenerTest {
    /** Android 8 to 10 have no default for any of these. */
    @Test
    fun everyMethodOfOldAndroidVersionsIsImplemented() {
        val own = FixListener::class.java.declaredMethods.map { it.name }
        for (name in listOf("onLocationChanged", "onStatusChanged", "onProviderEnabled", "onProviderDisabled")) assertTrue(name, name in own)
    }
}
