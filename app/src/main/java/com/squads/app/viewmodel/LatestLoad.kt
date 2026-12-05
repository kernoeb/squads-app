package com.squads.app.viewmodel

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/**
 * Runs one load at a time: a new load cancels the one in progress, and only the latest load
 * clears [loading], so an older load that ends first cannot hide the loading state.
 */
internal class LatestLoad(
    private val scope: CoroutineScope,
    private val loading: MutableStateFlow<Boolean>,
) {
    private var job: Job? = null

    fun launch(block: suspend CoroutineScope.() -> Unit) {
        job?.cancel()
        // Set before the body runs, so no frame shows "not loading" between the call and the start.
        loading.value = true
        // Started lazily so the job is stored before its body can reach the finally block.
        val next =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } finally {
                    if (job === coroutineContext[Job]) loading.value = false
                }
            }
        job = next
        next.start()
    }

    fun cancel() {
        job?.cancel()
        job = null
        loading.value = false
    }
}
