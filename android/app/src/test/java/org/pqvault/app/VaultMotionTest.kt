package org.pqvault.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class VaultMotionTest {
    @Test fun entranceIsShortMonotonicAndDoesNotOvershoot() {
        val animation = TargetBasedAnimation(vaultEnterSpec, Float.VectorConverter, 0f, 1f)
        assertEquals(220_000_000L, animation.durationNanos)
        var previous = 0f
        for (milliseconds in 0..220 step 10) {
            val progress = animation.getValueFromNanos(milliseconds * 1_000_000L)
            assertTrue(progress in previous..1f)
            previous = progress
        }
        assertEquals(1f, previous, 0f)
    }

    @Test fun disabledAndroidMotionSnapsWithoutIntermediateFrames() {
        var frames = 0
        val clock = object : MonotonicFrameClock {
            override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R = onFrame(++frames * 16_000_000L)
        }
        val disabled = object : MotionDurationScale { override val scaleFactor = 0f }
        runBlocking(clock + disabled) {
            val progress = Animatable(0f)
            progress.animateTo(1f, vaultEnterSpec) { assertEquals(1f, value, 0f) }
            assertEquals(1f, progress.value, 0f)
        }
        assertTrue(frames <= 2)
    }

    @Test fun themePreservesBothSchemesAndBlendsIntermediateColors() {
        val light = vaultColorScheme(false)
        val dark = vaultColorScheme(true)
        assertEquals(light.toString(), interpolateVaultColorScheme(0f).toString())
        assertEquals(dark.toString(), interpolateVaultColorScheme(1f).toString())
        val middle = interpolateVaultColorScheme(0.5f)
        assertNotEquals(light.surface, middle.surface)
        assertNotEquals(dark.surface, middle.surface)
        assertNotEquals(light.onSurface, middle.onSurface)
        assertNotEquals(dark.onSurface, middle.onSurface)
    }
}
