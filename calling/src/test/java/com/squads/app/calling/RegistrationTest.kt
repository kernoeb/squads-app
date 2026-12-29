package com.squads.app.calling

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RegistrationTest {
    @Test fun `registration resumes the pending join`() =
        runBlocking {
            val registered =
                flow {
                    emit(false)
                    emit(true)
                }
            assertEquals("callback", awaitRegistration(registered, { "callback" }, flowOf(true)))
        }

    @Test fun `cancelled join ignores registration`() =
        runBlocking {
            assertNull(awaitRegistration(flowOf(true), { error("stale call") }, flowOf(false)))
        }

    @Test fun `disconnected socket never reuses cached address`() =
        runBlocking {
            assertNull(awaitRegistration(MutableStateFlow(false), { "stale" }, flowOf(true), 50))
        }
}
