package `in`.kisancoldlink.app.notifications

import `in`.kisancoldlink.app.domain.model.StorageAlert

/**
 * Storage-admin alerts (ADR-034): ring once when an alert opens, ring again every [reRingMs] while it stays open and
 * unacknowledged, never for acknowledged or cleared alerts. Pure Kotlin, unit-tested.
 */
class StorageAlertWatcher(private val reRingMs: Long = 5 * 60 * 1000L) {
    private val lastRung = mutableMapOf<String, Long>()

    /** Alerts that should ring now (most urgent first: the backend lists newest first). */
    fun due(active: List<StorageAlert>, nowMs: Long): List<StorageAlert> {
        val open = active.filter { it.open }
        lastRung.keys.retainAll(open.map { it.id }.toSet())
        return open.filter { a -> lastRung[a.id]?.let { nowMs - it >= reRingMs } ?: true }
            .onEach { lastRung[it.id] = nowMs }
    }

    /** Opened on screen: restart the re-ring clock so it doesn't ring again while being handled. */
    fun seen(alertId: String, nowMs: Long) {
        lastRung[alertId] = nowMs
    }
}
