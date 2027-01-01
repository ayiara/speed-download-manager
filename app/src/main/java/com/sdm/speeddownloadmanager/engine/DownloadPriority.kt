package com.sdm.speeddownloadmanager.engine

/**
 * Priority levels for queued downloads stored as integer columns in Room (`download_tasks.priority`).
 * Higher numeric values are dispatched first by [DownloadQueueCoordinator].
 */
object DownloadPriority {
    const val LOW = -1
    const val NORMAL = 0
    const val HIGH = 1

    fun normalize(value: Int): Int = when {
        value > NORMAL -> HIGH
        value < NORMAL -> LOW
        else -> NORMAL
    }

    fun nextCycle(current: Int): Int = when (normalize(current)) {
        LOW -> NORMAL
        NORMAL -> HIGH
        else -> LOW
    }
}
