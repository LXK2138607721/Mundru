package com.lumina.cleaner.core.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HapticThrottleTest {
    @Test
    fun heavyFeedbackCanImmediatelyFollowATick() {
        val throttle = HapticThrottle()
        assertTrue(throttle.allowTick(100L, enabled = true, swipeEnabled = true, force = false))
        assertTrue(throttle.allowCommit(101L))
        assertFalse(throttle.allowCommit(102L))
    }

    @Test
    fun forcedTickStillRespectsTheMasterSwitch() {
        val throttle = HapticThrottle()
        assertFalse(throttle.allowTick(100L, enabled = false, swipeEnabled = true, force = true))
        assertFalse(throttle.allowTick(100L, enabled = true, swipeEnabled = false, force = false))
        assertTrue(throttle.allowTick(100L, enabled = true, swipeEnabled = false, force = true))
    }
}
