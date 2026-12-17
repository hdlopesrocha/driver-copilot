package com.roadcopilot.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

/** Application-wide dispatchers, injectable for tests. */
data class AppDispatchers(
    val main: CoroutineDispatcher = Dispatchers.Main,
    val default: CoroutineDispatcher = Dispatchers.Default,
    val io: CoroutineDispatcher = Dispatchers.IO,
)

fun interface TimeProvider {
    fun nowMillis(): Long

    companion object {
        val SYSTEM = TimeProvider { System.currentTimeMillis() }
    }
}
