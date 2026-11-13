package `in`.kisancoldlink.app.features.lot

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import `in`.kisancoldlink.app.R
import `in`.kisancoldlink.app.core.design.KclCard
import `in`.kisancoldlink.app.core.design.KclColors
import `in`.kisancoldlink.app.core.design.Pill
import `in`.kisancoldlink.app.core.design.SectionTitle
import `in`.kisancoldlink.app.core.networking.AppError
import `in`.kisancoldlink.app.core.networking.apiCall
import `in`.kisancoldlink.app.core.utils.Money
import `in`.kisancoldlink.app.core.utils.Numbers
import `in`.kisancoldlink.app.data.dto.AddOptionsDto
import `in`.kisancoldlink.app.data.dto.CropOptionDto
import `in`.kisancoldlink.app.data.dto.NewLotRequestDto
import `in`.kisancoldlink.app.data.remote.KisanApi
import `in`.kisancoldlink.app.domain.model.AppLanguage
import `in`.kisancoldlink.app.domain.model.ColdStorageSuggestion
import `in`.kisancoldlink.app.domain.model.FarmerLot
import `in`.kisancoldlink.app.domain.model.LotSession
import `in`.kisancoldlink.app.domain.repository.SessionRepository
import `in`.kisancoldlink.app.features.call.errorText
import `in`.kisancoldlink.app.features.home.storageLabel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The signed-in farmer's lots and the lots they may add (ADR-042). Every figure still comes from the backend. */
class FarmerLotsRepository @Inject constructor(private val api: KisanApi) {
    suspend fun farmer(session: LotSession): Result<Pair<List<FarmerLot>, AddOptionsDto>> =
        apiCall { api.farmer(session.lotId, session.token).data.let { d -> d.lots.map { it.toDomain() } to d.addOptions } }

    suspend fun add(session: LotSession, commodity: String, quantity: Double, storage: String): Result<FarmerLot> =
        apiCall { api.newLot(session.lotId, NewLotRequestDto(commodity, quantity, storage), session.token).data.toDomain() }
}

data class LotSwitcherState(
    val current: String? = null,
    val lots: List<FarmerLot> = emptyList(),
    val options: AddOptionsDto = AddOptionsDto(),
    val language: AppLanguage = AppLanguage.TELUGU,
    val saving: Boolean = false,
    val error: AppError? = null,
)

@HiltViewModel
class LotSwitcherViewModel @Inject constructor(
    private val sessions: SessionRepository,
    private val repo: FarmerLotsRepository,
) : ViewModel() {
    private val _state = MutableStateFlow(LotSwitcherState())
    val state: StateFlow<LotSwitcherState> = _state.asStateFlow()

    init { reload() }

    fun reload() {
        viewModelScope.launch {
            val session = sessions.session.first() ?: return@launch
            val language = sessions.language.first()
            repo.farmer(session).onSuccess { (lots, opts) ->
                _state.update { it.copy(current = session.lotId, lots = lots, options = opts, language = language) }
            }.onFailure { e -> _state.update { it.copy(current = session.lotId, language = language, error = e as? AppError) } }
        }
    }

    fun select(lot: FarmerLot) {
        viewModelScope.launch {
            sessions.saveSession(lot.toSession())
            _state.update { it.copy(current = lot.lotId) }
        }
    }

    /** Returns true when saved; the new lot becomes the selected one. */
    fun add(commodity: String, quantity: Double, storage: String, onDone: () -> Unit) {
        viewModelScope.launch {
            val session = sessions.session.first() ?: return@launch
            _state.update { it.copy(saving = true, error = null) }
            repo.add(session, commodity, quantity, storage).onSuccess { lot ->
                sessions.saveSession(lot.toSession())
                _state.update { it.copy(saving = false, current = lot.lotId, lots = it.lots + lot) }
                onDone()
            }.onFailure { e -> _state.update { it.copy(saving = false, error = e as? AppError) } }
        }
    }
}

/** Drop-down at the top of Home: switch between the farmer's crops, or add another lot. */
@Composable
fun LotSwitcher(viewModel: LotSwitcherViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    var adding by remember { mutableStateOf(false) }
    val current = state.lots.firstOrNull { it.lotId == state.current }
    Box(Modifier.fillMaxWidth()) {
        OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth().testTag("lot_switcher")) {
            Text(
                current?.let { "${it.crop(state.language)} · ${Numbers.plain(it.quantityQuintals)} q" }
                    ?: stringResource(R.string.lot_switch_label),
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f),
            )
            Icon(Icons.Filled.ArrowDropDown, contentDescription = stringResource(R.string.lot_switch_label))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.lots.forEach { lot ->
                DropdownMenuItem(
                    text = { Text("${lot.crop(state.language)} · ${Numbers.plain(lot.quantityQuintals)} q · ${storageLabel(lot.storageOption)}") },
                    onClick = { open = false; viewModel.select(lot) },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.add_lot), color = KclColors.Forest) },
                leadingIcon = { Icon(Icons.Filled.Add, contentDescription = null, tint = KclColors.Forest) },
                onClick = { open = false; adding = true },
                modifier = Modifier.testTag("add_lot"),
            )
        }
    }
    if (adding) {
        AddLotDialog(state, onDismiss = { adding = false }, onSave = { c, q, s -> viewModel.add(c, q, s) { adding = false } })
    }
}

@Composable
private fun AddLotDialog(state: LotSwitcherState, onDismiss: () -> Unit, onSave: (String, Double, String) -> Unit) {
    val crops = state.options.commodities
    var crop by remember { mutableStateOf<CropOptionDto?>(crops.firstOrNull()) }
    LaunchedEffect(crops) { if (crop == null) crop = crops.firstOrNull() }
    var qty by remember { mutableStateOf("") }
    var storage by remember { mutableStateOf("home_ambient") }
    var cropOpen by remember { mutableStateOf(false) }
    val quantity = qty.toDoubleOrNull()?.takeIf { it > 0 }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.add_lot)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (crops.isEmpty()) {
                    Text(stringResource(R.string.add_lot_none))
                    return@Column
                }
                Text(stringResource(R.string.add_lot_crop), style = MaterialTheme.typography.labelLarge)
                Box {
                    OutlinedButton(onClick = { cropOpen = true }, modifier = Modifier.fillMaxWidth().testTag("add_lot_crop")) {
                        Text(crop?.let { if (state.language == AppLanguage.TELUGU) it.cropTe else it.cropEn }.orEmpty(), Modifier.weight(1f))
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = cropOpen, onDismissRequest = { cropOpen = false }) {
                        crops.forEach { c ->
                            DropdownMenuItem(text = { Text(if (state.language == AppLanguage.TELUGU) c.cropTe else c.cropEn) },
                                onClick = { crop = c; cropOpen = false })
                        }
                    }
                }
                OutlinedTextField(qty, { qty = it.filter { ch -> ch.isDigit() || ch == '.' } },
                    label = { Text(stringResource(R.string.add_lot_quantity)) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth().testTag("add_lot_qty"))
                Text(stringResource(R.string.add_lot_storage), style = MaterialTheme.typography.labelLarge)
                state.options.storageOptions.forEach { id ->
                    Row(Modifier.fillMaxWidth().selectable(storage == id, onClick = { storage = id }),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = storage == id, onClick = { storage = id })
                        Text(storageLabel(id))
                    }
                }
                if (crop?.mandis?.any { it.distanceEstimated } == true) {
                    Text(stringResource(R.string.add_lot_estimated), style = MaterialTheme.typography.bodySmall, color = KclColors.Muted)
                }
                state.error?.let { Text(errorText(it), color = KclColors.Danger, style = MaterialTheme.typography.bodySmall) }
            }
        },
        confirmButton = {
            TextButton(onClick = { crop?.let { c -> quantity?.let { onSave(c.commodity, it, storage) } } },
                enabled = !state.saving && crop != null && quantity != null, modifier = Modifier.testTag("add_lot_save")) {
                Text(stringResource(R.string.add_lot_save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.add_lot_cancel)) } },
    )
}

/** "Babai, there is a cold storage nearby": shown only when the backend found it leaves more money (ADR-041). */
@Composable
fun ColdStorageCard(s: ColdStorageSuggestion) {
    KclCard(Modifier.testTag("cold_storage_card"), tint = KclColors.Sage) {
        SectionTitle(stringResource(R.string.cs_title))
        Text(stringResource(R.string.cs_body, s.name, Numbers.plain(s.distanceKm), Money.inr(s.transportToStorage),
            s.shelfLifeWithout, s.shelfLifeCold), style = MaterialTheme.typography.bodyLarge)
        Text(stringResource(R.string.cs_profit, s.market, s.days, Money.inr(s.netRevenue), Money.inr(s.gain)),
            style = MaterialTheme.typography.titleMedium, color = KclColors.Forest)
        if (s.demo) Pill(stringResource(R.string.cs_demo), KclColors.DangerSoft, KclColors.Ink)
        if (s.estimate) Text(stringResource(R.string.cs_estimate), style = MaterialTheme.typography.bodySmall, color = KclColors.Muted)
    }
}
