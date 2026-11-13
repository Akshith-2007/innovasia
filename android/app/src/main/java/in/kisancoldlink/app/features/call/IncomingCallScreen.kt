package `in`.kisancoldlink.app.features.call

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import `in`.kisancoldlink.app.R
import `in`.kisancoldlink.app.core.design.BigButton
import `in`.kisancoldlink.app.core.design.KclColors
import `in`.kisancoldlink.app.core.design.RaithannaAvatar
import `in`.kisancoldlink.app.domain.model.AlertStatus
import `in`.kisancoldlink.app.domain.repository.AlertRepository
import `in`.kisancoldlink.app.domain.repository.SessionRepository
import `in`.kisancoldlink.app.notifications.AlertNotifications
import `in`.kisancoldlink.app.notifications.RaithannaAlertService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class IncomingResult { NONE, ANSWERED, DECLINED }

@HiltViewModel
class IncomingCallViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val sessions: SessionRepository,
    private val alerts: AlertRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val alertId: String = savedState["alertId"] ?: ""
    private val _result = MutableStateFlow(IncomingResult.NONE)
    private val ringer = `in`.kisancoldlink.app.notifications.Ringer(context)

    init {
        // The screen rings itself (loop + vibration); the notification's sound is cancelled to avoid two ringtones.
        AlertNotifications.cancelIncoming(context)
        ringer.start()
    }

    override fun onCleared() {
        ringer.stop()
        super.onCleared()
    }
    val result: StateFlow<IncomingResult> = _result.asStateFlow()

    fun answer() = finish(AlertStatus.ANSWERED, IncomingResult.ANSWERED)
    fun decline() = finish(AlertStatus.DECLINED, IncomingResult.DECLINED)

    private fun finish(status: AlertStatus, result: IncomingResult) {
        if (_result.value != IncomingResult.NONE) return // ignore double taps
        _result.value = result
        ringer.stop()
        AlertNotifications.cancelIncoming(context)
        RaithannaAlertService.markHandled(context, alertId)
        viewModelScope.launch {
            sessions.session.first()?.let { alerts.report(it, alertId, status) } // best effort; the call works offline of this
        }
    }
}

@Composable
fun IncomingCallScreen(onAnswered: () -> Unit, onDeclined: () -> Unit, viewModel: IncomingCallViewModel = hiltViewModel()) {
    val result by viewModel.result.collectAsStateWithLifecycle()
    LaunchedEffect(result) {
        when (result) {
            IncomingResult.ANSWERED -> onAnswered()
            IncomingResult.DECLINED -> onDeclined()
            IncomingResult.NONE -> Unit
        }
    }
    IncomingCallContent(viewModel::answer, viewModel::decline)
}

@Composable
fun IncomingCallContent(onAnswer: () -> Unit, onDecline: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(KclColors.ForestDeep).safeDrawingPadding().padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text(stringResource(R.string.call_kisan), style = MaterialTheme.typography.labelMedium, color = KclColors.Sage)
        RaithannaAvatar(200.dp, speaking = true, description = stringResource(R.string.assistant_name))
        Text(stringResource(R.string.assistant_name), style = MaterialTheme.typography.displaySmall, color = KclColors.White)
        Text(stringResource(R.string.incoming_text), style = MaterialTheme.typography.titleMedium, color = KclColors.Amber,
            textAlign = TextAlign.Center, modifier = Modifier.testTag("incoming_text"))
        Spacer(Modifier.weight(1f))
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            BigButton(stringResource(R.string.decline), onDecline, icon = Icons.Filled.CallEnd, container = KclColors.Danger,
                modifier = Modifier.weight(1f).testTag("decline"))
            BigButton(stringResource(R.string.answer), onAnswer, icon = Icons.Filled.Call, container = KclColors.Earth,
                modifier = Modifier.weight(1f).testTag("answer"))
        }
    }
}
