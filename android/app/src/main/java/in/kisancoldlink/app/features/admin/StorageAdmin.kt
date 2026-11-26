package `in`.kisancoldlink.app.features.admin

import android.content.Context
import android.media.MediaPlayer
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.CallEnd
import androidx.compose.material.icons.filled.Hearing
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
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
import `in`.kisancoldlink.app.core.design.KclCard
import `in`.kisancoldlink.app.core.design.KclColors
import `in`.kisancoldlink.app.core.design.KeyValue
import `in`.kisancoldlink.app.core.design.LoadingBox
import `in`.kisancoldlink.app.core.design.MessageBox
import `in`.kisancoldlink.app.core.design.Pill
import `in`.kisancoldlink.app.core.design.RaithannaAvatar
import `in`.kisancoldlink.app.core.design.SecondaryButton
import `in`.kisancoldlink.app.core.design.SectionTitle
import `in`.kisancoldlink.app.core.networking.AppError
import `in`.kisancoldlink.app.domain.model.AppLanguage
import `in`.kisancoldlink.app.domain.model.StorageAlert
import `in`.kisancoldlink.app.domain.model.StorageAlertKind
import `in`.kisancoldlink.app.domain.model.StorageStatus
import `in`.kisancoldlink.app.domain.repository.SessionRepository
import `in`.kisancoldlink.app.domain.repository.StorageRepository
import `in`.kisancoldlink.app.features.call.errorText
import `in`.kisancoldlink.app.features.onboarding.LanguageButton
import `in`.kisancoldlink.app.notifications.AlertNotifications
import `in`.kisancoldlink.app.notifications.RaithannaAlertService
import `in`.kisancoldlink.app.notifications.Ringer
import `in`.kisancoldlink.app.notifications.storageAlertClip
import `in`.kisancoldlink.app.notifications.storageAlertText
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject

private fun c(v: Double?) = v?.let { String.format(Locale.US, "%.1f °C", it) } ?: "—"

// ---------- Login ------------------------------------------------------------------------------------------------

@HiltViewModel
class AdminLoginViewModel @Inject constructor(private val storage: StorageRepository, private val sessions: SessionRepository) : ViewModel() {
    data class UiState(val loading: Boolean = false, val error: AppError? = null, val done: Boolean = false)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun login(password: String) {
        if (_state.value.loading || password.isBlank()) return
        _state.value = UiState(loading = true)
        viewModelScope.launch {
            storage.login(password).fold(
                onSuccess = { sessions.saveAdmin(password); _state.value = UiState(done = true) },
                onFailure = { _state.value = UiState(error = it as? AppError) },
            )
        }
    }
}

@Composable
fun AdminLoginScreen(onDone: () -> Unit, onBack: () -> Unit, viewModel: AdminLoginViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.done) { if (state.done) onDone() }
    var pw by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        RaithannaAvatar(112.dp, description = stringResource(R.string.assistant_name))
        Text(stringResource(R.string.admin_login_title), style = MaterialTheme.typography.headlineMedium, color = KclColors.ForestDeep)
        Text(stringResource(R.string.admin_login_body), style = MaterialTheme.typography.bodyLarge, color = KclColors.Muted, textAlign = TextAlign.Center)
        OutlinedTextField(pw, { pw = it }, label = { Text(stringResource(R.string.admin_password)) }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth().testTag("admin_pw"))
        if (state.loading) LoadingBox(stringResource(R.string.loading))
        else BigButton(stringResource(R.string.admin_sign_in), { viewModel.login(pw) }, modifier = Modifier.testTag("admin_sign_in"))
        state.error?.let {
            MessageBox(if (it is AppError.Unauthorized) stringResource(R.string.admin_wrong_password) else errorText(it))
        }
        SecondaryButton(stringResource(R.string.confirm_no), onBack)
    }
}

// ---------- Dashboard --------------------------------------------------------------------------------------------

data class AdminUiState(
    val status: StorageStatus? = null,
    val alerts: List<StorageAlert> = emptyList(),
    val error: AppError? = null,
    val busy: Boolean = false,
)

@HiltViewModel
class AdminHomeViewModel @Inject constructor(
    private val storage: StorageRepository,
    private val sessions: SessionRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val _state = MutableStateFlow(AdminUiState())
    val state: StateFlow<AdminUiState> = _state.asStateFlow()
    val language: StateFlow<AppLanguage> = sessions.language.stateIn(viewModelScope, SharingStarted.Eagerly, AppLanguage.TELUGU)

    init {
        viewModelScope.launch {
            while (isActive) { refresh(); delay(5_000) } // live readings every 5 s, like the ESP32
        }
    }

    private suspend fun pw() = sessions.adminPassword.first().orEmpty()

    suspend fun refresh() {
        val p = pw()
        val status = storage.status(p)
        val alerts = storage.alerts(p)
        _state.update {
            it.copy(status = status.getOrNull() ?: it.status, alerts = alerts.getOrNull() ?: it.alerts,
                error = (status.exceptionOrNull() ?: alerts.exceptionOrNull()) as? AppError)
        }
    }

    fun setPump(on: Boolean) = act { storage.setPump(pw(), on) }
    fun setLanguage(l: AppLanguage) = viewModelScope.launch { sessions.setLanguage(l) }

    private fun act(block: suspend () -> Result<Unit>) {
        if (_state.value.busy) return
        _state.update { it.copy(busy = true) }
        viewModelScope.launch {
            val r = block()
            refresh()
            _state.update { it.copy(busy = false, error = r.exceptionOrNull() as? AppError ?: it.error) }
        }
    }

    fun signOut(then: () -> Unit) = viewModelScope.launch {
        RaithannaAlertService.stop(context)
        sessions.clearAdmin()
        then()
    }
}

@Composable
fun AdminHomeScreen(onSignedOut: () -> Unit, onHearAlert: (String) -> Unit = {}, viewModel: AdminHomeViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val language by viewModel.language.collectAsStateWithLifecycle()
    AdminHomeContent(state, language, viewModel::setPump, onHearAlert, viewModel::setLanguage) { viewModel.signOut(onSignedOut) }
}

@Composable
fun AdminHomeContent(
    state: AdminUiState, language: AppLanguage, onPump: (Boolean) -> Unit, onHear: (String) -> Unit,
    onLanguage: (AppLanguage) -> Unit, onSignOut: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(R.string.admin_title), style = MaterialTheme.typography.headlineMedium, color = KclColors.ForestDeep)
        `in`.kisancoldlink.app.features.home.CallPermissionsCard()
        state.alerts.forEach { AlertCard(it, onHear) }
        val s = state.status
        if (s == null) {
            if (state.error != null) MessageBox(errorText(state.error)) else LoadingBox(stringResource(R.string.loading))
        } else {
            KclCard(Modifier.testTag("chamber_card")) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    SectionTitle(stringResource(R.string.admin_chamber))
                    Pill(stringResource(if (s.online) R.string.admin_online else R.string.admin_offline),
                        if (s.online) KclColors.Sage else KclColors.DangerSoft, if (s.online) KclColors.ForestDeep else KclColors.Danger)
                }
                KeyValue(stringResource(R.string.admin_chamber_temp), c(s.chamberC), bold = true)
                KeyValue(stringResource(R.string.admin_humidity), s.humidityPct?.let { "${it.toInt()} %" } ?: "—")
                KeyValue(stringResource(R.string.admin_cooling_temp), c(s.coolingC), bold = true)
                KeyValue(stringResource(R.string.admin_limits), if (s.upperC != null) "${c(s.lowerC)} – ${c(s.upperC)}" else stringResource(R.string.admin_limits_unset))
                KeyValue(stringResource(R.string.admin_pcm), s.pcmHours?.let { String.format(Locale.US, "%.1f h (%d%%)", it, s.pcmPercent ?: 0) } ?: "—")
            }
            KclCard {
                SectionTitle(stringResource(R.string.admin_pump))
                KeyValue(stringResource(R.string.admin_pump_now), stringResource(if (s.pumpOnReported == true) R.string.admin_on else R.string.admin_off), bold = true)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BigButton(stringResource(R.string.admin_pump_on), { onPump(true) }, enabled = !state.busy, modifier = Modifier.weight(1f).testTag("pump_on"))
                    BigButton(stringResource(R.string.admin_pump_off), { onPump(false) }, enabled = !state.busy, container = KclColors.Danger,
                        modifier = Modifier.weight(1f).testTag("pump_off"))
                }
            }
        }
        KclCard {
            SectionTitle(stringResource(R.string.language))
            `in`.kisancoldlink.app.features.onboarding.LanguagePicker(language, onLanguage)
        }
        SecondaryButton(stringResource(R.string.sign_out), onSignOut)
    }
}

@Composable
private fun AlertCard(a: StorageAlert, onHear: (String) -> Unit) {
    KclCard(Modifier.testTag("alert_${a.kind.code}"), tint = KclColors.DangerSoft) {
        Text(stringResource(storageAlertText(a.kind)), style = MaterialTheme.typography.titleMedium, color = KclColors.Danger)
        AlertValues(a)
        Text(stringResource(R.string.alert_rings_again), style = MaterialTheme.typography.bodySmall, color = KclColors.Muted)
        SecondaryButton(stringResource(R.string.alert_hear_steps), { onHear(a.id) }, icon = Icons.Filled.Hearing)
    }
}

@Composable
private fun AlertValues(a: StorageAlert) {
    when (a.kind) {
        StorageAlertKind.FAILSAFE -> a.failsafeSeconds?.let { KeyValue(stringResource(R.string.admin_failsafe_for), "${it / 60} min") }
        else -> {
            KeyValue(stringResource(R.string.admin_chamber_temp), c(a.chamberC))
            KeyValue(stringResource(R.string.admin_cooling_temp), c(a.coolingC))
            if (a.kind == StorageAlertKind.CHAMBER_HOT) KeyValue(stringResource(R.string.admin_limit), c(a.upperC))
        }
    }
}

// ---------- Alert call -------------------------------------------------------------------------------------------

enum class AlertCallStage { RINGING, SPEAKING, FINISHED, ENDED }

/**
 * Critical alert as a phone call (ADR-034): ring -> answer -> Raithanna explains the problem and the steps (fixed clip
 * bundled with the app). Answering marks the alert handled on the backend; declining lets it ring again in 5 minutes.
 */
@HiltViewModel
class StorageAlertViewModel @Inject constructor(
    savedState: SavedStateHandle,
    private val storage: StorageRepository,
    private val sessions: SessionRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {
    private val alertId: String = savedState["alertId"] ?: ""
    private val ring: Boolean = savedState["ring"] ?: true
    data class UiState(val alert: StorageAlert? = null, val stage: AlertCallStage = AlertCallStage.RINGING, val error: AppError? = null)
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()
    private val ringer = Ringer(context)
    private var clip: MediaPlayer? = null

    init {
        AlertNotifications.cancelIncoming(context) // the screen rings itself
        RaithannaAlertService.markHandled(context, alertId)
        if (ring) ringer.start()
        viewModelScope.launch {
            val pw = sessions.adminPassword.first().orEmpty()
            storage.alerts(pw).onSuccess { list -> _state.update { it.copy(alert = list.firstOrNull { a -> a.id == alertId }) } }
                .onFailure { e -> _state.update { it.copy(error = e as? AppError) } }
            if (!ring) answer() // opened from the dashboard: go straight to Raithanna's explanation
        }
    }

    fun answer() {
        if (_state.value.stage != AlertCallStage.RINGING) return
        ringer.stop()
        _state.update { it.copy(stage = AlertCallStage.SPEAKING) }
        viewModelScope.launch {
            val pw = sessions.adminPassword.first().orEmpty()
            storage.acknowledge(pw, alertId) // answering the call = handled; no separate button
            play()
        }
    }

    fun replay() {
        if (_state.value.stage != AlertCallStage.FINISHED) return
        _state.update { it.copy(stage = AlertCallStage.SPEAKING) }
        viewModelScope.launch { play() }
    }

    private suspend fun play() {
        val kind = _state.value.alert?.kind
        if (kind == null) {
            _state.update { it.copy(stage = AlertCallStage.FINISHED) }
            return
        }
        val language = sessions.language.first()
        clip?.release()
        clip = MediaPlayer.create(context, storageAlertClip(kind, language))?.apply {
            setOnCompletionListener { _state.update { s -> s.copy(stage = AlertCallStage.FINISHED) } }
            start()
        } ?: run { _state.update { it.copy(stage = AlertCallStage.FINISHED) }; null }
    }

    /** Decline (still ringing) leaves the alert open so it rings again in 5 minutes; end call after listening. */
    fun end() {
        stopSound()
        _state.update { it.copy(stage = AlertCallStage.ENDED) }
    }

    private fun stopSound() {
        ringer.stop()
        clip?.release()
        clip = null
    }

    override fun onCleared() {
        stopSound()
        super.onCleared()
    }
}

@Composable
fun StorageAlertScreen(onDone: () -> Unit, viewModel: StorageAlertViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.stage) { if (state.stage == AlertCallStage.ENDED) onDone() }
    StorageAlertContent(state, viewModel::answer, viewModel::replay, viewModel::end)
}

@Composable
fun StorageAlertContent(state: StorageAlertViewModel.UiState, onAnswer: () -> Unit, onReplay: () -> Unit, onEnd: () -> Unit) {
    Column(
        Modifier.fillMaxSize().background(KclColors.ForestDeep).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.storage_alert_title), style = MaterialTheme.typography.titleLarge, color = KclColors.Amber)
        val speaking = state.stage == AlertCallStage.SPEAKING
        RaithannaAvatar(170.dp, speaking = speaking || state.stage == AlertCallStage.RINGING, description = stringResource(R.string.assistant_name))
        Text(stringResource(R.string.assistant_name), style = MaterialTheme.typography.displaySmall, color = KclColors.White)
        Text(
            stringResource(when (state.stage) {
                AlertCallStage.RINGING -> R.string.alert_call_ringing
                AlertCallStage.SPEAKING -> R.string.call_speaking
                else -> R.string.alert_call_done
            }),
            style = MaterialTheme.typography.titleMedium, color = KclColors.Amber, modifier = Modifier.testTag("alert_call_status"),
        )
        `in`.kisancoldlink.app.core.design.Waveform(active = speaking)
        val a = state.alert
        if (a != null) {
            KclCard(tint = KclColors.DangerSoft) {
                Text(stringResource(storageAlertText(a.kind)), style = MaterialTheme.typography.titleMedium, color = KclColors.Danger,
                    modifier = Modifier.testTag("storage_alert_text"))
                AlertValues(a)
            }
        } else if (state.error != null) {
            Text(errorText(state.error), color = KclColors.White)
        }
        when (state.stage) {
            AlertCallStage.RINGING -> Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                BigButton(stringResource(R.string.decline), onEnd, icon = Icons.Filled.CallEnd, container = KclColors.Danger,
                    modifier = Modifier.weight(1f).testTag("alert_decline"))
                BigButton(stringResource(R.string.answer), onAnswer, icon = Icons.Filled.Call, container = KclColors.Earth,
                    modifier = Modifier.weight(1f).testTag("alert_answer"))
            }
            AlertCallStage.SPEAKING -> BigButton(stringResource(R.string.end_call), onEnd, icon = Icons.Filled.CallEnd,
                container = KclColors.Danger, modifier = Modifier.testTag("alert_end"))
            AlertCallStage.FINISHED -> {
                BigButton(stringResource(R.string.replay_report), onReplay, icon = Icons.Filled.Replay, container = KclColors.Amber,
                    content = KclColors.Ink, modifier = Modifier.testTag("alert_replay"))
                BigButton(stringResource(R.string.end_call), onEnd, icon = Icons.Filled.CallEnd, container = KclColors.Danger,
                    modifier = Modifier.testTag("alert_end"))
            }
            AlertCallStage.ENDED -> Unit
        }
    }
}
