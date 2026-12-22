package org.kena.app.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * When the app is locked. It starts locked, and locks again after 2 minutes in the background or 5 minutes
 * without use. [elapsed] is time since the phone started, so changing the clock does not help.
 */
class Lock(private val elapsed: () -> Long) {
    private val state = MutableStateFlow(true)
    val locked: StateFlow<Boolean> = state.asStateFlow()

    private var usedAt = 0L
    private var hiddenAt: Long? = null

    fun unlock() {
        usedAt = elapsed()
        hiddenAt = null
        state.value = false
    }

    fun lock() {
        state.value = true
    }

    /** A touch or a scan. It does not revive an app that has already been unused too long. */
    fun used() {
        check()
        usedAt = elapsed()
    }

    fun hidden() {
        hiddenAt = elapsed()
    }

    fun shown() {
        hiddenAt?.let { if (elapsed() - it >= HIDDEN_MILLIS) lock() }
        hiddenAt = null
        check()
    }

    fun check() {
        if (elapsed() - usedAt >= UNUSED_MILLIS) lock()
    }

    companion object {
        const val HIDDEN_MILLIS = 2 * 60_000L
        const val UNUSED_MILLIS = 5 * 60_000L
    }
}
