package `in`.kisancoldlink.app.data.dto

import `in`.kisancoldlink.app.domain.model.FarmerLot
import `in`.kisancoldlink.app.domain.model.HorizonUnavailable
import `in`.kisancoldlink.app.domain.model.LivePrice
import `in`.kisancoldlink.app.domain.model.LotDetail
import `in`.kisancoldlink.app.domain.model.LotInfo
import `in`.kisancoldlink.app.domain.model.MandiResult
import `in`.kisancoldlink.app.domain.model.MarketSnapshot
import `in`.kisancoldlink.app.domain.model.Recommendation
import `in`.kisancoldlink.app.domain.model.SaleOption
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Shapes mirror backend/app/api/mobile.py and backend/app/services/{mobile,lot}_service.py exactly.

@Serializable
data class EnvelopeDto<T>(val data: T, val meta: Map<String, kotlinx.serialization.json.JsonElement> = emptyMap())

@Serializable
data class IdentifyRequestDto(val name: String, val phone: String)

@Serializable
data class AdvisoryRequestDto(val stage: String, val language: String, val audio: Boolean = true,
                              val market: String? = null, val offset: Int = 0)

@Serializable
data class SegmentDto(
    val level: Int = 1,
    @SerialName("focus_market") val focusMarket: String? = null,
    @SerialName("next_offset") val nextOffset: Int? = null,
    @SerialName("market_count") val marketCount: Int = 0,
)

@Serializable
data class LotSummaryDto(
    @SerialName("lot_id") val lotId: String,
    @SerialName("farmer_name") val farmerName: String,
    val village: String? = null,
    val state: String,
    val district: String? = null,
    val commodity: String,
    @SerialName("crop_te") val cropTe: String,
    @SerialName("crop_en") val cropEn: String,
    @SerialName("quantity_quintals") val quantityQuintals: Double,
    @SerialName("storage_option") val storageOption: String = "sell_now",
    @SerialName("mandi_count") val mandiCount: Int = 0,
    val token: String = "",
) {
    fun toDomain() = FarmerLot(lotId, token, farmerName, village, state, district, commodity, cropTe, cropEn,
        quantityQuintals, storageOption, mandiCount)
}

@Serializable
data class LotDto(
    val id: String,
    @SerialName("farmer_name") val farmerName: String,
    val village: String? = null,
    val state: String,
    val district: String? = null,
    val commodity: String,
    @SerialName("quantity_quintals") val quantityQuintals: Double,
    @SerialName("transport_rate_per_quintal_km") val transportRate: Double,
    @SerialName("market_fee_pct") val marketFeePct: Double? = null,
    @SerialName("storage_option") val storageOption: String? = null,
)

@Serializable
data class ErrorDto(val code: String = "", val message: String = "")

@Serializable
data class ObservationDto(val date: String, @SerialName("modal_price") val modalPrice: Double)

@Serializable
data class OptionDto(
    val days: Int,
    @SerialName("price_per_quintal") val pricePerQuintal: Double,
    @SerialName("sellable_quintals") val sellableQuintals: Double,
    @SerialName("storage_cost") val storageCost: Double = 0.0,
    @SerialName("transport_cost") val transportCost: Double = 0.0,
    @SerialName("market_fee") val marketFee: Double = 0.0,
    @SerialName("net_revenue") val netRevenue: Double,
    val profit: Double? = null,
    @SerialName("vs_sell_now") val vsSellNow: Double? = null,
    @SerialName("forecast_test_mape") val forecastTestMape: Double? = null,
    val estimate: Boolean = false,
    val live: Boolean = false,
) {
    fun toDomain() = SaleOption(days, pricePerQuintal, sellableQuintals, transportCost, marketFee, storageCost,
        netRevenue, profit, vsSellNow, forecastTestMape, estimate, live)
}

@Serializable
data class HorizonDto(val days: Int, val reason: String = "")

@Serializable
data class StorageOptionDto(val id: String? = null, val name: String? = null)

@Serializable
data class ForecastDayDto(val day: Int, val date: String, @SerialName("modal_price") val modalPrice: Double)

@Serializable
data class MandiDto(
    val market: String,
    val district: String? = null,
    @SerialName("distance_km") val distanceKm: Double,
    @SerialName("transport_cost_per_quintal") val transportPerQuintal: Double = 0.0,
    val available: Boolean,
    val error: ErrorDto? = null,
    @SerialName("latest_observation") val latestObservation: ObservationDto? = null,
    val options: List<OptionDto> = emptyList(),
    val best: OptionDto? = null,
    @SerialName("unavailable_horizons") val unavailableHorizons: List<HorizonDto> = emptyList(),
    @SerialName("storage_option") val storageOption: StorageOptionDto? = null,
    @SerialName("forecast_days") val forecastDays: List<ForecastDayDto> = emptyList(),
    @SerialName("estimate_only") val estimateOnly: Boolean = false,
) {
    fun toDomain() = MandiResult(
        market, district, distanceKm, transportPerQuintal, available, error?.message,
        latestObservation?.date, latestObservation?.modalPrice, options.map { it.toDomain() }, best?.toDomain(),
        unavailableHorizons.map { HorizonUnavailable(it.days, it.reason) }, storageOption?.name,
        forecastDays.map { `in`.kisancoldlink.app.domain.model.ForecastDay(it.day, it.date, it.modalPrice) }, estimateOnly,
    )
}

@Serializable
data class RecommendationDto(
    val market: String,
    @SerialName("distance_km") val distanceKm: Double,
    val option: OptionDto,
    @SerialName("margin_over_next_best") val marginOverNextBest: Double? = null,
)

@Serializable
data class ComparisonDto(
    val mandis: List<MandiDto>,
    val recommendation: RecommendationDto? = null,
    val assumptions: List<String> = emptyList(),
    @SerialName("cold_storage_suggestion") val coldStorageSuggestion: ColdStorageSuggestionDto? = null,
)

@Serializable
data class SnapshotDto(
    @SerialName("arrival_date") val arrivalDate: String,
    @SerialName("min_price") val minPrice: Double? = null,
    @SerialName("max_price") val maxPrice: Double? = null,
    @SerialName("modal_price") val modalPrice: Double,
    @SerialName("source_kind") val sourceKind: String? = null,
    val live: Boolean = false,
)

@Serializable
data class SourceDto(val live: Boolean = false, val cached: Boolean = true, @SerialName("third_party") val thirdParty: Boolean = false)

@Serializable
data class LotViewDto(
    val lot: LotDto,
    val summary: LotSummaryDto,
    val comparison: ComparisonDto,
    val market: Map<String, SnapshotDto> = emptyMap(),
    val source: SourceDto? = null,
) {
    fun toDomain() = LotDetail(
        lot = LotInfo(lot.id, lot.farmerName, lot.village, lot.state, lot.district, lot.commodity, summary.cropTe,
            summary.cropEn, lot.quantityQuintals, lot.transportRate, lot.marketFeePct, lot.storageOption ?: "sell_now"),
        mandis = comparison.mandis.map { it.toDomain() },
        recommendation = comparison.recommendation?.let { Recommendation(it.market, it.distanceKm, it.option.toDomain(), it.marginOverNextBest) },
        market = market.mapValues { (k, v) ->
            MarketSnapshot(k, v.arrivalDate, v.minPrice, v.maxPrice, v.modalPrice, v.live, v.sourceKind == "third_party_mirror")
        },
        sourceThirdParty = source?.thirdParty == true || market.values.any { it.sourceKind == "third_party_mirror" },
        assumptions = comparison.assumptions,
        coldStorage = comparison.coldStorageSuggestion?.toDomain(),
    )
}

@Serializable
data class AudioDto(val key: String, val voice: String = "", val path: String)

@Serializable
data class AdvisoryDto(
    val stage: String,
    val language: String,
    val script: String,
    val crop: String = "",
    val narration: String = "template",
    val audio: AudioDto? = null,
    @SerialName("tts_error") val ttsError: ErrorDto? = null,
    val segment: SegmentDto? = null,
)

@Serializable
data class PriceRecordDto(
    val market: String,
    @SerialName("arrival_date") val arrivalDate: String? = null,
    @SerialName("min_price") val minPrice: Double? = null,
    @SerialName("max_price") val maxPrice: Double? = null,
    @SerialName("modal_price") val modalPrice: Double,
)

@Serializable
data class LiveMarketDto(val records: List<PriceRecordDto> = emptyList(), val source: SourceDto? = null) {
    /** Live only when the backend says the values came from data.gov.in in this request window. */
    fun toDomain(): LivePrice? = records.maxByOrNull { it.arrivalDate ?: "" }?.let {
        LivePrice(it.market, it.arrivalDate ?: "", it.minPrice, it.maxPrice, it.modalPrice, source?.live == true)
    }
}

@Serializable
data class AlertDto(val id: String, val status: String, @SerialName("created_at") val createdAt: String = "")

@Serializable
data class AlertEnvelopeDto(val alert: AlertDto? = null)

@Serializable
data class AlertUpdateDto(val status: String)

@Serializable
data class DeviceReadingDto(
    @SerialName("chamber_temp_c") val chamber: Double? = null,
    @SerialName("humidity_pct") val humidity: Double? = null,
    @SerialName("coil_temp_c") val coil: Double? = null,
    @SerialName("pump_on") val pumpOn: Boolean? = null,
)

@Serializable
data class AutoDto(@SerialName("upper_c") val upper: Double? = null, @SerialName("lower_c") val lower: Double? = null)

@Serializable
data class PcmEstimateDto(
    val configured: Boolean = false,
    @SerialName("remaining_hours") val remainingHours: Double? = null,
    @SerialName("state_of_charge") val soc: Double? = null,
)

@Serializable
data class DeviceStatusDto(
    val mode: String = "manual",
    @SerialName("pump_on") val pumpOn: Boolean = false,
    val online: Boolean = false,
    @SerialName("seconds_since_seen") val secondsSinceSeen: Double? = null,
    @SerialName("last_reading") val lastReading: DeviceReadingDto? = null,
    val auto: AutoDto = AutoDto(),
    @SerialName("pcm_estimate") val pcm: PcmEstimateDto? = null,
) {
    fun toDomain() = `in`.kisancoldlink.app.domain.model.StorageStatus(
        online, secondsSinceSeen, lastReading?.chamber, lastReading?.humidity, lastReading?.coil, lastReading?.pumpOn,
        pumpOn, mode, auto.upper, auto.lower, pcm?.remainingHours?.takeIf { pcm.configured },
        pcm?.soc?.takeIf { pcm.configured }?.let { (it * 100).toInt() },
    )
}

@Serializable
data class DeviceAlertValuesDto(
    @SerialName("chamber_temp_c") val chamber: Double? = null,
    @SerialName("coil_temp_c") val coil: Double? = null,
    @SerialName("upper_c") val upper: Double? = null,
    @SerialName("failsafe_seconds") val failsafeSeconds: Int? = null,
)

@Serializable
data class DeviceAlertDto(
    val id: String,
    val kind: String,
    val status: String,
    @SerialName("created_at") val createdAt: String,
    val values: DeviceAlertValuesDto = DeviceAlertValuesDto(),
) {
    fun toDomain() = `in`.kisancoldlink.app.domain.model.StorageAlertKind.fromCode(kind)?.let {
        `in`.kisancoldlink.app.domain.model.StorageAlert(id, it, status == "open", createdAt, values.chamber, values.coil,
            values.upper, values.failsafeSeconds)
    }
}

@Serializable
data class DeviceAlertsDto(val active: List<DeviceAlertDto> = emptyList())

@Serializable
data class PumpControlDto(@SerialName("pump_on") val pumpOn: Boolean)

// --- Farmer-added lots and cold-storage suggestion (ADR-042 / ADR-041) ---

@Serializable
data class NewMandiDto(
    val market: String,
    val district: String? = null,
    @SerialName("distance_km") val distanceKm: Double,
    @SerialName("distance_estimated") val distanceEstimated: Boolean = false,
)

@Serializable
data class CropOptionDto(
    val commodity: String,
    @SerialName("crop_te") val cropTe: String,
    @SerialName("crop_en") val cropEn: String,
    val mandis: List<NewMandiDto> = emptyList(),
)

@Serializable
data class AddOptionsDto(
    val commodities: List<CropOptionDto> = emptyList(),
    @SerialName("storage_options") val storageOptions: List<String> = emptyList(),
)

@Serializable
data class FarmerDto(val lots: List<LotSummaryDto> = emptyList(), @SerialName("add_options") val addOptions: AddOptionsDto = AddOptionsDto())

@Serializable
data class NewLotRequestDto(
    val commodity: String,
    @SerialName("quantity_quintals") val quantityQuintals: Double,
    @SerialName("storage_option") val storageOption: String,
)

@Serializable
data class ColdStoreDto(
    val name: String,
    val district: String? = null,
    @SerialName("distance_km") val distanceKm: Double,
    @SerialName("rent_per_quintal_month") val rentPerQuintalMonth: Double,
    val demo: Boolean = false,
)

@Serializable
data class ColdStorageSuggestionDto(
    @SerialName("cold_storage") val coldStorage: ColdStoreDto,
    val market: String,
    val days: Int,
    @SerialName("transport_to_storage") val transportToStorage: Double,
    @SerialName("storage_cost") val storageCost: Double = 0.0,
    @SerialName("net_revenue") val netRevenue: Double,
    @SerialName("net_without") val netWithout: Double,
    val gain: Double,
    @SerialName("shelf_life_days_without") val shelfWithout: Int,
    @SerialName("shelf_life_days_cold") val shelfCold: Int,
    val estimate: Boolean = false,
) {
    fun toDomain() = `in`.kisancoldlink.app.domain.model.ColdStorageSuggestion(
        coldStorage.name, coldStorage.distanceKm, coldStorage.demo, market, days, transportToStorage, storageCost,
        netRevenue, netWithout, gain, shelfWithout, shelfCold, estimate,
    )
}
