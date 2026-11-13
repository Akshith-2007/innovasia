package `in`.kisancoldlink.app.notifications

import `in`.kisancoldlink.app.domain.model.AlertStatus
import `in`.kisancoldlink.app.domain.model.CallAlert
import org.junit.Assert.assertEquals
import org.junit.Test

class AlertWatcherTest {
    private val w = AlertWatcher()

    @Test fun ringsOncePerAlert() {
        assertEquals(AlertWatcher.Action.None, w.onPoll(null))
        assertEquals(AlertWatcher.Action.Ring("a"), w.onPoll(CallAlert("a", AlertStatus.PENDING)))
        assertEquals(AlertWatcher.Action.None, w.onPoll(CallAlert("a", AlertStatus.RINGING))) // keeps ringing, no re-ring
    }

    @Test fun stopsWhenClosedElsewhere() {
        w.onPoll(CallAlert("a", AlertStatus.PENDING))
        assertEquals(AlertWatcher.Action.StopRinging("a"), w.onPoll(CallAlert("a", AlertStatus.EXPIRED)))
        assertEquals(AlertWatcher.Action.None, w.onPoll(CallAlert("a", AlertStatus.EXPIRED)))
    }

    @Test fun answeredOnScreenNeverRingsAgain() {
        w.onPoll(CallAlert("a", AlertStatus.PENDING))
        w.handled("a")
        assertEquals(AlertWatcher.Action.None, w.onPoll(CallAlert("a", AlertStatus.RINGING))) // server not updated yet
    }

    @Test fun newAlertFromAdminRingsAgain() {
        w.onPoll(CallAlert("a", AlertStatus.PENDING)); w.handled("a")
        assertEquals(AlertWatcher.Action.Ring("b"), w.onPoll(CallAlert("b", AlertStatus.PENDING)))
    }

    @Test fun ringingAlertAfterServiceRestartStillRings() {
        assertEquals(AlertWatcher.Action.Ring("a"), w.onPoll(CallAlert("a", AlertStatus.RINGING)))
    }
}
