package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class MotionTest {
    @Test
    fun `lerp returns endpoints`() {
        assertEquals(1f, lerpFloat(1f, 0.44f, 0f), 0f)
        assertEquals(0.44f, lerpFloat(1f, 0.44f, 1f), 0f)
    }

    @Test
    fun `lerp is linear`() {
        assertEquals(42f, lerpFloat(48f, 36f, 0.5f), 0f)
    }

    @Test
    fun `lerp clamps the fraction`() {
        assertEquals(1f, lerpFloat(1f, 0.44f, -1f), 0f)
        assertEquals(0.44f, lerpFloat(1f, 0.44f, 2f), 0f)
    }
}
