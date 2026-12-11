package com.windinput.ime.keyboard

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyHapticsTest {

    /** 强度单调：调大一定不会变轻 */
    @Test
    fun amplitudeAndDurationGrowWithStrength() {
        for (s in 5 until 100) {
            assertTrue(KeyHaptics.amplitudeFor(s + 1) >= KeyHaptics.amplitudeFor(s))
            assertTrue(KeyHaptics.durationFor(s + 1) >= KeyHaptics.durationFor(s))
        }
    }

    /** 两端落在振动器接受的范围里：幅度 0 会抛异常，255 是上限 */
    @Test
    fun boundsAreValid() {
        assertEquals(255, KeyHaptics.amplitudeFor(100))
        assertTrue(KeyHaptics.amplitudeFor(0) >= 1)
        assertEquals(20L, KeyHaptics.durationFor(100))
    }

    private fun route(mode: KeyHaptics.Mode, vib: Boolean = true, prim: Boolean = true, amp: Boolean = true) =
        KeyHaptics.resolveRoute(mode, vib, prim, amp)

    @Test
    fun autoPicksFinestSupported() {
        assertEquals(KeyHaptics.Route.PRIMITIVE, route(KeyHaptics.Mode.AUTO))
        assertEquals(KeyHaptics.Route.AMPLITUDE, route(KeyHaptics.Mode.AUTO, prim = false))
        assertEquals(KeyHaptics.Route.DURATION, route(KeyHaptics.Mode.AUTO, prim = false, amp = false))
    }

    @Test
    fun forcedModeFallsBackWhenUnsupported() {
        assertEquals(KeyHaptics.Route.DURATION, route(KeyHaptics.Mode.AMPLITUDE, amp = false))
        assertEquals(KeyHaptics.Route.AMPLITUDE, route(KeyHaptics.Mode.AMPLITUDE))
        assertEquals(KeyHaptics.Route.DURATION, route(KeyHaptics.Mode.DURATION))
    }

    @Test
    fun systemModeOrNoVibratorUsesSystemFeedback() {
        assertEquals(KeyHaptics.Route.SYSTEM, route(KeyHaptics.Mode.SYSTEM))
        assertEquals(KeyHaptics.Route.SYSTEM, route(KeyHaptics.Mode.AUTO, vib = false))
    }

    private fun applies(key: String, route: KeyHaptics.Route, amp: Boolean = true) =
        KeyHaptics.paramApplies("ui.android.haptic_$key", route, amp)

    @Test
    fun pulseOnlyForAmplitudeAndPrimitiveTypeOnlyForPrimitive() {
        assertTrue(applies("pulse_ms", KeyHaptics.Route.AMPLITUDE))
        assertTrue(!applies("pulse_ms", KeyHaptics.Route.PRIMITIVE))
        assertTrue(!applies("pulse_ms", KeyHaptics.Route.DURATION))
        assertTrue(applies("primitive", KeyHaptics.Route.PRIMITIVE))
        assertTrue(!applies("primitive", KeyHaptics.Route.AMPLITUDE))
    }

    @Test
    fun systemRouteHidesEveryTuningParam() {
        for (k in listOf("strength", "wake_ms", "usage", "warmup", "pulse_ms", "primitive")) {
            assertTrue(k, !applies(k, KeyHaptics.Route.SYSTEM))
        }
        assertTrue(!applies("warmup", KeyHaptics.Route.DURATION, amp = false))
    }
}
