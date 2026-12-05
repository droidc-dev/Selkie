package io.github.keplersj.selkie.link

/** All times are monotonic milliseconds. The caller serializes access, including scheduled drains. */
internal class GuestNotificationLimiter(
    private val now: () -> Long,
    private val schedule: (Long?) -> Unit,
    private val post: (Item) -> Boolean,
    private val cancel: (Id) -> Unit,
    private val isPromoted: (String) -> Boolean,
) {
    internal data class App(val container: String, val identity: String, val name: String, val job: Boolean = false)
    internal sealed interface Id {
        data class Guest(val key: String) : Id
        data class Summary(val container: String, val identity: String) : Id
    }
    internal sealed interface Item {
        val id: Id
        data class Guest(val notification: GuestNotification) : Item {
            override val id = Id.Guest(notification.key)
        }
        data class Summary(val app: App, val count: Int) : Item {
            override val id = Id.Summary(app.container, app.identity)
        }
    }

    private data class Known(val app: App, val suppressed: Boolean)
    private data class Burst(val arrivals: ArrayDeque<Long> = ArrayDeque(), val suppressed: MutableMap<String, Long> = mutableMapOf())
    private data class Active(val item: Item, val lastPost: Long)

    private val known = mutableMapOf<String, Known>()
    private val bursts = mutableMapOf<Pair<String, String>, Burst>()
    private val pending = linkedMapOf<Id, Item>()
    private val active = linkedMapOf<Id, Active>()
    private var tokens = 4.0
    private var refilledAt = now()

    fun show(n: GuestNotification) {
        val time = now()
        expire(time)
        val previous = known[n.key]
        if (previous != null) {
            if (!previous.suppressed) pending[Id.Guest(n.key)] = Item.Guest(n)
        } else {
            val container = GuestNotification.splitScopedKey(n.key)?.first.orEmpty()
            val identity = n.appId?.takeIf { it.isNotBlank() }?.let { "id:$it" }
                ?: n.appName?.takeIf { it.isNotBlank() }?.let { "name:$it" } ?: ""
            val app = App(container, identity, n.source?.takeIf { it.isNotBlank() } ?: "Desktop app", n.job)
            val burst = bursts.getOrPut(container to identity) { Burst() }
            while (burst.arrivals.firstOrNull()?.let { it <= time - MINUTE } == true) burst.arrivals.removeFirst()
            val suppressed = burst.arrivals.size >= 10
            burst.arrivals.addLast(time)
            if (burst.arrivals.size > 10) burst.arrivals.removeFirst()
            known[n.key] = Known(app, suppressed)
            if (suppressed) {
                burst.suppressed[n.key] = time
                updateSummary(app, burst)
            } else {
                pending[Id.Guest(n.key)] = Item.Guest(n)
            }
        }
        drain()
    }

    fun remove(key: String) {
        val previous = known.remove(key)
        removeId(Id.Guest(key))
        if (previous?.suppressed == true) {
            bursts[previous.app.container to previous.app.identity]?.let {
                it.suppressed.remove(key)
                updateSummary(previous.app, it)
            }
        }
        drain()
    }

    fun removeContainer(container: String) {
        known.filterValues { it.app.container == container }.keys.toList().forEach { known.remove(it) }
        bursts.keys.filter { it.first == container }.toList().forEach { bursts.remove(it) }
        (pending.keys + active.keys).filter {
            when (it) {
                is Id.Guest -> GuestNotification.splitScopedKey(it.key)?.first == container
                is Id.Summary -> it.container == container
            }
        }.distinct().forEach { removeId(it) }
        drain()
    }

    fun dismissSummary(container: String, identity: String) {
        bursts[container to identity]?.suppressed?.let { suppressed ->
            suppressed.keys.forEach { key -> known[key]?.let { known[key] = it.copy(suppressed = false) } }
            suppressed.clear()
        }
        removeId(Id.Summary(container, identity))
        drain()
    }

    private fun removeId(id: Id) {
        pending.remove(id)
        if (active.remove(id) != null) cancel(id)
    }

    private fun updateSummary(app: App, burst: Burst) {
        val id = Id.Summary(app.container, app.identity)
        if (burst.suppressed.isEmpty()) removeId(id)
        else pending[id] = Item.Summary(app, burst.suppressed.size)
    }

    private fun expire(time: Long) {
        for ((key, burst) in bursts.toMap()) {
            while (burst.arrivals.firstOrNull()?.let { it <= time - MINUTE } == true) burst.arrivals.removeFirst()
            val expired = burst.suppressed.filterValues { it <= time - MINUTE }.keys
            if (expired.isNotEmpty()) {
                val app = expired.firstNotNullOfOrNull { known[it]?.app }
                expired.toList().forEach {
                    burst.suppressed.remove(it)
                    known[it]?.let { entry -> known[it] = entry.copy(suppressed = false) }
                }
                if (app != null) updateSummary(app, burst)
            }
            if (burst.arrivals.isEmpty() && burst.suppressed.isEmpty()) bursts.remove(key)
        }
    }

    fun drain() {
        val time = now()
        expire(time)
        tokens = (tokens + (time - refilledAt).coerceAtLeast(0) / 250.0).coerceAtMost(4.0)
        refilledAt = time
        while (tokens >= 1 && pending.isNotEmpty()) {
            val next = pending.values.firstOrNull { item ->
                val previous = active[item.id]
                item !is Item.Guest || previous == null || !isPromoted(item.notification.key) ||
                    time - previous.lastPost >= 1_000
            } ?: break
            pending.remove(next.id)
            if (next.id !in active && active.size >= 40) {
                val victim = active.entries.firstOrNull { (_, value) ->
                    val item = value.item
                    item is Item.Summary || (item is Item.Guest && item.notification.priority !in listOf("high", "urgent"))
                }?.key
                if (victim == null) continue
                removeId(victim)
            }
            tokens -= 1
            if (post(next)) active[next.id] = Active(next, time)
        }
        val tokenWait = if (tokens < 1) kotlin.math.ceil((1 - tokens) * 250).toLong() else 0L
        val pendingWait = pending.values.minOfOrNull { item ->
            val previous = active[item.id]
            val promotionWait = if (item is Item.Guest && previous != null && isPromoted(item.notification.key))
                (previous.lastPost + 1_000 - time).coerceAtLeast(0) else 0L
            maxOf(tokenWait, promotionWait)
        }
        val expiryWait = bursts.values.flatMap { burst ->
            listOfNotNull(burst.arrivals.firstOrNull(), burst.suppressed.values.minOrNull())
        }.minOrNull()?.let { (it + MINUTE - time).coerceAtLeast(0) }
        schedule(listOfNotNull(pendingWait, expiryWait).minOrNull())
    }

    companion object {
        private const val MINUTE = 60_000L
    }
}
