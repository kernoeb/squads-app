package com.squads.app.ui.chats

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IsNearOldestTest {
    @Test
    fun `is false while the top of the list is far off screen`() {
        assertFalse(isNearOldest(lastVisibleIndex = 20, totalItems = 100, threshold = 5))
    }

    @Test
    fun `is true once the last rows come within the threshold`() {
        assertFalse(isNearOldest(lastVisibleIndex = 93, totalItems = 100, threshold = 5))
        assertTrue(isNearOldest(lastVisibleIndex = 94, totalItems = 100, threshold = 5))
        assertTrue(isNearOldest(lastVisibleIndex = 99, totalItems = 100, threshold = 5))
    }

    @Test
    fun `is true when the whole chat fits on screen`() {
        assertTrue(isNearOldest(lastVisibleIndex = 4, totalItems = 5))
    }

    @Test
    fun `is false before the list has rows`() {
        assertFalse(isNearOldest(lastVisibleIndex = null, totalItems = 0))
        assertFalse(isNearOldest(lastVisibleIndex = null, totalItems = 10))
    }
}
