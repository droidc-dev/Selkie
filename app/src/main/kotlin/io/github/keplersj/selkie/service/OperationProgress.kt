package io.github.keplersj.selkie.service

internal object OperationProgress {
    val segments = listOf(100, 100, 100)
    val boundaries = listOf(100, 200)

    fun position(phase: String, current: Long, total: Long?): Int? {
        val index = when (phase) {
            "starting", "resolve", "verify", "download" -> 0
            "unpack" -> 1
            else -> 2
        }
        if (total == null || total <= 0) return null
        val fraction = (current.toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
        return index * 100 + (fraction * 100).toInt()
    }

    fun percent(position: Int) = position.coerceIn(0, 300) / 3
}

internal class OperationPromotion {
    private var operationId: String? = null
    private var dismissed = false

    fun start(id: String) {
        operationId = id
        dismissed = false
    }

    fun dismiss(id: String?) {
        if (id == operationId && id != null) dismissed = true
    }

    fun canPromote(id: String, allowed: Boolean) = id == operationId && allowed && !dismissed

    fun finish(id: String) {
        if (id == operationId) operationId = null
    }
}
