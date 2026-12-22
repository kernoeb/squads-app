package com.squads.app.data.push

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PushThreadTest {
    @Test
    fun `skip current and legacy channels`() {
        assertTrue(isChannelThread("19:channel@thread.tacv2"))
        assertTrue(isChannelThread("19:legacy@thread.skype"))
        assertTrue(isChannelThread("19:legacy@THREAD.SKYPE"))
    }

    @Test
    fun `skip the Teams feeds that are not chats`() {
        assertTrue(isSystemThread("48:notifications"))
        assertTrue(isSystemThread("48:calllogs"))
        assertFalse(isSystemThread("19:a_b@unq.gbl.spaces"))
    }

    @Test
    fun `keep direct group and meeting chats`() {
        assertFalse(isChannelThread("19:a_b@unq.gbl.spaces"))
        assertFalse(isChannelThread("19:group@thread.v2"))
        assertFalse(isChannelThread("19:meeting_example@thread.v2"))
    }
}
