package com.squads.app.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSerializable
import androidx.compose.runtime.setValue
import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.rememberDecoratedNavEntries
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.runtime.serialization.NavKeySerializer
import androidx.savedstate.compose.serialization.serializers.MutableStateSerializer

/**
 * Create a navigation state that persists across config changes and process death.
 * Adapted from android/nav3-recipes/multiplestacks.
 */
@Composable
fun rememberNavigationState(
    startRoute: NavKey,
    topLevelRoutes: Set<NavKey>,
): NavigationState {
    val topLevelRoute =
        rememberSerializable(
            startRoute,
            topLevelRoutes,
            serializer = MutableStateSerializer(NavKeySerializer()),
        ) {
            mutableStateOf(startRoute)
        }

    val backStacks = topLevelRoutes.associateWith { key -> rememberNavBackStack(key) }

    return remember(startRoute, topLevelRoutes) {
        NavigationState(
            startRoute = startRoute,
            topLevelRoute = topLevelRoute,
            backStacks = backStacks,
        )
    }
}

class NavigationState(
    val startRoute: NavKey,
    topLevelRoute: MutableState<NavKey>,
    val backStacks: Map<NavKey, NavBackStack<NavKey>>,
) {
    var topLevelRoute: NavKey by topLevelRoute

    @Composable
    fun toDecoratedEntries(entryProvider: (NavKey) -> NavEntry<NavKey>): List<NavEntry<NavKey>> {
        val decoratedEntries =
            backStacks.mapValues { (_, stack) ->
                val decorators =
                    listOf(
                        rememberSaveableStateHolderNavEntryDecorator<NavKey>(),
                        rememberSharedViewModelStoreNavEntryDecorator<NavKey>(),
                    )
                rememberDecoratedNavEntries(
                    backStack = stack,
                    entryDecorators = decorators,
                    entryProvider = entryProvider,
                )
            }

        val current = decoratedEntries[topLevelRoute] ?: emptyList()
        // Show a page opened from Search above the Search page, so Back slides back to it.
        val top = backStacks[topLevelRoute]?.lastOrNull()
        if (top is SearchTarget && top.fromSearch && topLevelRoute != Search && current.isNotEmpty()) {
            return decoratedEntries[Search].orEmpty() + current.last()
        }
        return current
    }
}

class Navigator(
    private val state: NavigationState,
) {
    fun navigate(route: NavKey) {
        if (route in state.backStacks.keys) {
            state.topLevelRoute = route
        } else {
            state.backStacks[state.topLevelRoute]?.add(route)
        }
    }

    /**
     * Opens [route] in [tab], so it uses that tab's view models, on top of the tab's first page.
     * Other pages open in that tab are closed: the tab's view model holds one selection at a time.
     */
    fun openInTab(
        tab: NavKey,
        route: NavKey,
    ) {
        val stack = state.backStacks[tab] ?: error("Stack for $tab not found")
        while (stack.size > 1) stack.removeAt(stack.lastIndex)
        stack.add(route)
        state.topLevelRoute = tab
    }

    /** Opens a chat from its notification. If its page is already on screen, it stays: closing it would stop its polling. */
    fun openChat(chatId: String) {
        val top = state.backStacks[ChatsList]?.lastOrNull()
        if (state.topLevelRoute == ChatsList && top is ChatDetail && top.chatId == chatId) return
        openInTab(ChatsList, ChatDetail(chatId = chatId))
    }

    fun openFromSearch(
        tab: NavKey,
        route: SearchTarget,
    ) = openInTab(tab, route)

    fun goBack() {
        val currentStack =
            state.backStacks[state.topLevelRoute]
                ?: error("Stack for ${state.topLevelRoute} not found")
        val currentRoute = currentStack.last()

        if (currentRoute == state.topLevelRoute) {
            state.topLevelRoute = state.startRoute
        } else {
            currentStack.removeLastOrNull()
            if (currentRoute is SearchTarget && currentRoute.fromSearch) state.topLevelRoute = Search
        }
    }
}
