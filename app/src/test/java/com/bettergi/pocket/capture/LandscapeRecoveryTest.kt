package com.bettergi.pocket.capture

import com.bettergi.pocket.capture.LandscapeRecovery.Decision
import org.junit.Assert.*
import org.junit.Test

class LandscapeRecoveryTest {
    private val recovery = LandscapeRecovery()
    private val pixels = ByteArray(48 * 24 * 4)
    private fun sample(time: Long) = recovery.frame(pixels, 48, 24, time)

    private fun resume() {
        recovery.resized(true, 0)
        recovery.resized(false, 1_000)
        recovery.resized(true, 7_000)
    }

    @Test fun firstLaunchAndPortraitDoNotRebindDuringLoading() {
        recovery.resized(false, 0)
        recovery.resized(true, 200)
        assertEquals(Decision.NONE, sample(8_000))
        recovery.resized(false, 9_000)
        assertEquals(Decision.NONE, sample(20_000))
        recovery.reset()
        recovery.resized(true, 30_000)
        assertEquals(Decision.NONE, sample(50_000))
    }

    @Test fun blankFramesRebindOnceThenWarnOnceUntilNextRotation() {
        resume()
        assertEquals(Decision.NONE, sample(7_000))
        assertEquals(Decision.NONE, sample(8_999))
        assertEquals(Decision.RECONNECT, sample(9_000))
        assertTrue(recovery.description.contains("全黑"))
        recovery.readerReplaced(9_100)
        assertEquals(Decision.NONE, sample(9_110))
        assertEquals(Decision.REPORT, sample(16_100))
        assertEquals(Decision.NONE, sample(26_200))
        recovery.resized(false, 30_000)
        recovery.resized(true, 33_000)
        assertEquals(Decision.NONE, sample(33_000))
        assertEquals(Decision.RECONNECT, sample(35_000))
    }

    @Test fun changingAlphaOnFrozenSurfaceDoesNotCountAsNewContent() {
        resume()
        pixels.fill(50)
        sample(7_000)
        for (i in 3 until pixels.size step 4) pixels[i] = 99
        assertEquals(Decision.RECONNECT, sample(9_001))
        assertTrue(recovery.description.contains("未变化"))
    }

    @Test fun portraitInLandscapeBufferIsDetectedEvenWhenMoving() {
        resume()
        sample(7_000)
        repeat(24) { y -> pixels.fill(85, (y * 48 + 16) * 4, (y * 48 + 32) * 4) }
        assertEquals(Decision.RECONNECT, sample(9_000))
        assertTrue(recovery.description.contains("黑边"))
    }

    @Test fun movingFramesWithoutGameMarkersHaveOneLongerRetry() {
        resume()
        pixels.fill(50)
        sample(7_000)
        pixels.fill(51)
        assertEquals(Decision.NONE, sample(9_000))
        assertEquals(Decision.RECONNECT, sample(12_000))
        recovery.readerReplaced(12_100)
        sample(12_200)
        pixels.fill(52)
        assertEquals(Decision.NONE, sample(19_100))
        assertEquals(Decision.NONE, sample(30_000))
    }

    @Test fun confirmedGameResumesImmediatelyAndDoesNotTriggerFurtherRecovery() {
        resume()
        sample(7_100)
        assertTrue(recovery.confirmed())
        assertFalse(recovery.confirmed())
        assertEquals(Decision.NONE, sample(17_000))
    }

    @Test fun lateFirstFrameIsCheckedBeforeAnotherRebind() {
        resume()
        assertEquals(Decision.NONE, sample(10_000))
        assertTrue(recovery.confirmed())
        assertEquals(Decision.NONE, sample(15_000))
    }
}
