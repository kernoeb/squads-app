package com.squads.app.ui.calling

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReshapingSinkTest {
    @Test
    fun `only a view with other proportions needs a redraw`() {
        assertTrue(sameShape(1920, 1080, 1080, 608))
        assertTrue(sameShape(960, 540, 1080, 608))
        assertFalse(sameShape(1920, 1080, 1080, 2412))
        assertFalse(sameShape(1920, 1200, 1080, 608))
        assertFalse(sameShape(1920, 1080, 0, 0))
    }
}
