package `in`.kisancoldlink.app.notifications

import `in`.kisancoldlink.app.domain.model.StorageAlert
import `in`.kisancoldlink.app.domain.model.StorageAlertKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StorageAlertWatcherTest {
    private fun alert(id: String, open: Boolean = true) = StorageAlert(id, StorageAlertKind.CHAMBER_HOT, open, "", 12.0, 4.0, 10.0, null)
    private val w = StorageAlertWatcher(reRingMs = 300_000)

    @Test fun ringsOnceThenAgainAfterFiveMinutes() {
        assertEquals(listOf("a"), w.due(listOf(alert("a")), 0).map { it.id })
        assertTrue(w.due(listOf(alert("a")), 60_000).isEmpty())
        assertEquals(listOf("a"), w.due(listOf(alert("a")), 300_000).map { it.id })
    }

    @Test fun acknowledgedOrClearedNeverRings() {
        assertTrue(w.due(listOf(alert("a", open = false)), 0).isEmpty())
        w.due(listOf(alert("b")), 0)
        assertTrue(w.due(emptyList(), 400_000).isEmpty()) // cleared
        assertEquals(listOf("b"), w.due(listOf(alert("b")), 400_001).map { it.id }) // reopened later rings again
    }

    @Test fun seenOnScreenPostponesReRing() {
        w.due(listOf(alert("a")), 0)
        w.seen("a", 250_000)
        assertTrue(w.due(listOf(alert("a")), 300_000).isEmpty())
    }
}
