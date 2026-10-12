package tw.luitl.noveltranslator.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranslateIntentTest {
    @Test
    fun `tap just before page start is kept`() {
        assertTrue(shouldKeepTranslateIntent(1_000, 1_500))
        assertTrue(shouldKeepTranslateIntent(1_000, 4_000))
    }

    @Test
    fun `old tap is not kept`() {
        assertFalse(shouldKeepTranslateIntent(1_000, 4_001))
    }

    @Test
    fun `no tap is not kept`() {
        assertFalse(shouldKeepTranslateIntent(null, 5_000))
    }

    @Test
    fun `clock going backwards is not kept`() {
        assertFalse(shouldKeepTranslateIntent(5_000, 4_000))
    }
}
