package com.squads.app.ui.navigation

import androidx.compose.runtime.mutableStateOf
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NavigatorTest {
    private val stacks: Map<NavKey, NavBackStack<NavKey>> =
        listOf(ChatsList, MailList, Search).associateWith { NavBackStack(it) }
    private val state = NavigationState(ChatsList, mutableStateOf(Search), stacks)
    private val navigator = Navigator(state)

    @Test
    fun `openFromSearch opens the page in its own tab`() {
        navigator.openFromSearch(ChatsList, ChatDetail("c1", fromSearch = true))
        assertEquals(ChatsList, state.topLevelRoute)
        assertEquals(listOf(ChatsList, ChatDetail("c1", fromSearch = true)), stacks.getValue(ChatsList).toList())
    }

    @Test
    fun `openFromSearch closes pages already open in that tab`() {
        stacks.getValue(ChatsList).add(ChatDetail("old"))
        stacks.getValue(ChatsList).add(Profile)
        navigator.openFromSearch(ChatsList, ChatDetail("c1", fromSearch = true))
        assertEquals(listOf(ChatsList, ChatDetail("c1", fromSearch = true)), stacks.getValue(ChatsList).toList())
    }

    @Test
    fun `back from a page opened from search returns to search`() {
        navigator.openFromSearch(MailList, MailDetail("m1", fromSearch = true))
        navigator.goBack()
        assertEquals(Search, state.topLevelRoute)
        assertEquals(listOf<NavKey>(MailList), stacks.getValue(MailList).toList())
    }

    @Test
    fun `back from a page opened in its tab stays in the tab`() {
        navigator.navigate(ChatsList)
        navigator.navigate(ChatDetail("c1"))
        navigator.goBack()
        assertEquals(ChatsList, state.topLevelRoute)
        assertEquals(listOf<NavKey>(ChatsList), stacks.getValue(ChatsList).toList())
    }
}
