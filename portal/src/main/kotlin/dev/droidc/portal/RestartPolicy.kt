package dev.droidc.portal

/**
 * When to start a command in the container again. A run that lasted [healthyMs] or more resets the count; otherwise
 * each quick failure waits longer, and after [maxQuick] in a row it gives up (null).
 */
class RestartPolicy(private val healthyMs: Long = 10_000, private val maxQuick: Int = 3,
                    private val baseDelayMs: Long = 1_000) {
    private var quick = 0
    fun next(ranMs: Long): Long? {
        if (ranMs >= healthyMs) quick = 0
        quick++
        if (quick > maxQuick) return null
        return baseDelayMs * (1L shl (quick - 1))
    }
}
