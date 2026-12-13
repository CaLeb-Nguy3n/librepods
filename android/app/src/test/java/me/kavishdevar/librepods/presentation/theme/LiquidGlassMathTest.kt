package me.kavishdevar.librepods.presentation.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiquidGlassMathTest {

    @Test
    fun orbCenterFraction_staysInUnitBoundsAndIsPeriodic() {
        val (x0, y0) = LiquidGlassMath.orbCenterFraction(0f, 0.22f, 0.16f, 0.12f, 0.08f, 1f, 1f)
        val (x1, y1) = LiquidGlassMath.orbCenterFraction(1f, 0.22f, 0.16f, 0.12f, 0.08f, 1f, 1f)
        assertEquals(x0, x1, 0.001f)
        assertEquals(y0, y1, 0.001f)

        for (step in 0..100) {
            val phase = step / 100f
            val (x, y) = LiquidGlassMath.orbCenterFraction(phase, 0.5f, 0.5f, 0.4f, 0.4f, 2f, 3f)
            assertTrue("x out of bounds: $x", x in 0f..1f)
            assertTrue("y out of bounds: $y", y in 0f..1f)
        }
    }

    @Test
    fun shouldApplyRefractionLens_skipsTinyControlsAndBatterySaver() {
        val density = 3f // xxhdpi (40dp = 120px)
        val threshold = 40f * density

        // Tiny 36dp circular button -> MUST skip lens
        assertFalse(
            LiquidGlassMath.shouldApplyRefractionLens(
                minDimensionPx = 36f * density,
                minLensThresholdPx = threshold,
                requestedLens = true,
                reducedEffects = false
            )
        )

        // Exact 40dp boundary -> MUST skip lens
        assertFalse(
            LiquidGlassMath.shouldApplyRefractionLens(
                minDimensionPx = 40f * density,
                minLensThresholdPx = threshold,
                requestedLens = true,
                reducedEffects = false
            )
        )

        // 54dp pill -> applies lens
        assertTrue(
            LiquidGlassMath.shouldApplyRefractionLens(
                minDimensionPx = 54f * density,
                minLensThresholdPx = threshold,
                requestedLens = true,
                reducedEffects = false
            )
        )

        // Battery Saver active -> MUST skip lens even on large hero card
        assertFalse(
            LiquidGlassMath.shouldApplyRefractionLens(
                minDimensionPx = 220f * density,
                minLensThresholdPx = threshold,
                requestedLens = true,
                reducedEffects = true
            )
        )

        // Requested false -> MUST skip lens
        assertFalse(
            LiquidGlassMath.shouldApplyRefractionLens(
                minDimensionPx = 220f * density,
                minLensThresholdPx = threshold,
                requestedLens = false,
                reducedEffects = false
            )
        )
    }

    @Test
    fun clampRefractionDepth_capsAtSixtyPercentOfHalfMinDim() {
        // 100x60 lens -> half min dim = 30 -> 60% = 18
        assertEquals(18f, LiquidGlassMath.clampRefractionDepth(40f, 100f, 60f), 0.01f)
        assertEquals(12f, LiquidGlassMath.clampRefractionDepth(12f, 100f, 60f), 0.01f)
        assertEquals(0f, LiquidGlassMath.clampRefractionDepth(-5f, 100f, 60f), 0.01f)
    }

    @Test
    fun barWobbleAndRubberband_matchMeeTubePhysics() {
        assertEquals(0f, LiquidGlassMath.barWobble(0f), 0.0001f)
        assertEquals(0f, LiquidGlassMath.barWobble(1f), 0.0001f)
        assertTrue(LiquidGlassMath.barWobble(0.11f) > 0.4f)

        // Inside [0, 1] is identity
        assertEquals(0.5f, LiquidGlassMath.rubberband(0.5f), 0.0001f)
        // Overshoot past 1.0 stays bounded below 1.35
        val over = LiquidGlassMath.rubberband(3.0f)
        assertTrue("Expected rubberband(3.0) in (1.0, 1.35), got $over", over > 1.0f && over < 1.35f)
        // Undershoot below 0.0 stays bounded above -0.35
        val under = LiquidGlassMath.rubberband(-3.0f)
        assertTrue("Expected rubberband(-3.0) in (-0.35, 0.0), got $under", under < 0.0f && under > -0.35f)
    }
}
