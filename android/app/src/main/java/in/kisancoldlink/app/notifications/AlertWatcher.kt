package `in`.kisancoldlink.app.notifications

import `in`.kisancoldlink.app.domain.model.CallAlert

/**
 * Decides what each poll means: ring once per open alert, stop ringing when the alert is closed elsewhere
 * (answered on screen, declined, expired, or replaced by the admin). Pure Kotlin so it is unit-tested.
 */
class AlertWatcher {
    sealed interface Action {
        data object None : Action
        data class Ring(val alertId: String) : Action
        data class StopRinging(val alertId: String) : Action
    }

    private var ringing: String? = null
    private val handled = mutableSetOf<String>()

    fun onPoll(alert: CallAlert?): Action {
        val current = ringing
        if (alert == null || !alert.status.open) {
            if (alert != null) handled += alert.id
            return if (current != null) { ringing = null; Action.StopRinging(current) } else Action.None
        }
        if (alert.id == current || alert.id in handled) return Action.None
        ringing = alert.id
        return Action.Ring(alert.id)
    }

    /** The farmer answered or declined on this phone: never ring this alert again. */
    fun handled(alertId: String) {
        handled += alertId
        if (ringing == alertId) ringing = null
    }
}
