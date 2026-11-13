package `in`.kisancoldlink.app.domain.model

import java.io.File

enum class AppLanguage(val code: String) {
    TELUGU("te"), ENGLISH("en"), KANNADA("kn"), HINDI("hi");

    companion object {
        fun fromCode(code: String?): AppLanguage = entries.firstOrNull { it.code == code } ?: TELUGU
    }
}

/** What the phone remembers after identification: a lot reference and its access token, never the phone number. */
data class LotSession(val lotId: String, val token: String, val commodity: String, val cropTe: String, val cropEn: String) {
    fun crop(language: AppLanguage) = if (language == AppLanguage.TELUGU) cropTe else cropEn  // kn/hi: English crop name
}

/** An admin-created lot as returned by identification. */
data class FarmerLot(
    val lotId: String,
    val token: String,
    val farmerName: String,
    val village: String?,
    val state: String,
    val district: String?,
    val commodity: String,
    val cropTe: String,
    val cropEn: String,
    val quantityQuintals: Double,
    val storageOption: String,
    val mandiCount: Int,
) {
    fun toSession() = LotSession(lotId, token, commodity, cropTe, cropEn)
    fun crop(language: AppLanguage) = if (language == AppLanguage.TELUGU) cropTe else cropEn  // kn/hi: English crop name
}

/** One way to sell, with figures calculated by the backend (storage planner + forecasts). */
data class SaleOption(
    val days: Int,
    val pricePerQuintal: Double,
    val sellableQuintals: Double,
    val transportCost: Double,
    val marketFee: Double,
    val storageCost: Double,
    val netRevenue: Double,
    val profit: Double?,
    val vsSellNow: Double?,
    val forecastMapePct: Double?,
    /** Store-later figure from the mandi's recent average (no trained forecast for it). */
    val isEstimate: Boolean = false,
    /** Sell-now priced with today's price published on data.gov.in. */
    val isLive: Boolean = false,
) {
    /** Sale value before costs. 1 quintal = 100 kg; price is per quintal. */
    val grossValue: Double get() = sellableQuintals * pricePerQuintal
    val isForecast: Boolean get() = days > 0
    val isLoss: Boolean get() = netRevenue < 0
}

data class ForecastDay(val day: Int, val date: String, val modalPrice: Double)

data class HorizonUnavailable(val days: Int, val reason: String)

data class MandiResult(
    val market: String,
    val district: String?,
    val distanceKm: Double,
    val transportPerQuintal: Double,
    val available: Boolean,
    val unavailableReason: String?,
    val latestDate: String?,
    val latestModal: Double?,
    val options: List<SaleOption>,
    val best: SaleOption?,
    val unavailableHorizons: List<HorizonUnavailable>,
    val storageName: String?,
    /** Model forecast for each of the next 7 days (ADR-037). */
    val forecastDays: List<ForecastDay> = emptyList(),
    val estimateOnly: Boolean = false,
) {
    val sellNow: SaleOption? get() = options.firstOrNull { it.days == 0 }
}

data class Recommendation(val market: String, val distanceKm: Double, val option: SaleOption, val marginOverNextBest: Double?)

/** Latest observed price at a mandi. [live] is true only for prices fetched from data.gov.in today. */
data class MarketSnapshot(
    val market: String,
    val date: String,
    val minPrice: Double?,
    val maxPrice: Double?,
    val modalPrice: Double,
    val live: Boolean,
    val fromMirror: Boolean,
)

data class LotInfo(
    val id: String,
    val farmerName: String,
    val village: String?,
    val state: String,
    val district: String?,
    val commodity: String,
    val cropTe: String,
    val cropEn: String,
    val quantityQuintals: Double,
    val transportRatePerQuintalKm: Double,
    val marketFeePct: Double?,
    val storageOption: String,
) {
    fun crop(language: AppLanguage) = if (language == AppLanguage.TELUGU) cropTe else cropEn  // kn/hi: English crop name
}

data class LotDetail(
    val lot: LotInfo,
    val mandis: List<MandiResult>,
    val recommendation: Recommendation?,
    val market: Map<String, MarketSnapshot>,
    val sourceThirdParty: Boolean,
    val assumptions: List<String>,
    val coldStorage: ColdStorageSuggestion? = null,
) {
    /** Mandi to headline on the dashboard: the recommended one, else the first with data. */
    val headlineMandi: MandiResult? get() = mandis.firstOrNull { it.market == recommendation?.market } ?: mandis.firstOrNull { it.available }
}

data class LotDetailResult(val detail: LotDetail, val fromCache: Boolean, val fetchedAtMillis: Long)

/** REPORT = level 1 summary; MARKET = level 2 one mandi; MARKETS = level 3 chunk (ADR-038). */
enum class AdvisoryStage(val code: String) {
    GREETING("greeting"), REPORT("summary"), MARKET("market"), MARKETS("markets"), GOODBYE("goodbye");

    val isReportLevel: Boolean get() = this == REPORT || this == MARKET || this == MARKETS
}

/** Where a report level stopped and what the farmer can ask for next. */
data class Segment(val level: Int, val focusMarket: String?, val nextOffset: Int?, val marketCount: Int)

data class Advisory(
    val stage: AdvisoryStage,
    val language: AppLanguage,
    val script: String,
    /** Local MP3 ready to play, or null when the backend could not produce audio. */
    val audioFile: File?,
    /** Why there is no audio (not configured, timeout, download failed). Text is still shown. */
    val audioProblem: String?,
    val aiNarrated: Boolean,
    val segment: Segment? = null,
)

data class LivePrice(val market: String, val date: String, val minPrice: Double?, val maxPrice: Double?, val modalPrice: Double, val live: Boolean)

enum class AlertStatus(val code: String) {
    PENDING("pending"), RINGING("ringing"), ANSWERED("answered"), DECLINED("declined"), EXPIRED("expired");

    val open: Boolean get() = this == PENDING || this == RINGING

    companion object {
        fun fromCode(code: String): AlertStatus = entries.firstOrNull { it.code == code } ?: EXPIRED
    }
}

/** An admin's request for Raithanna to call this farmer. */
data class CallAlert(val id: String, val status: AlertStatus)

/** Who is signed in on this phone (ADR-034): a farmer (lot token) or the cold-storage admin (admin password). */
enum class Role { FARMER, STORAGE_ADMIN }

data class StorageStatus(
    val online: Boolean,
    val secondsSinceSeen: Double?,
    val chamberC: Double?,
    val humidityPct: Double?,
    val coolingC: Double?,
    val pumpOnReported: Boolean?,
    val pumpOnCommand: Boolean,
    val mode: String,
    val upperC: Double?,
    val lowerC: Double?,
    val pcmHours: Double?,
    val pcmPercent: Int?,
)

enum class StorageAlertKind(val code: String) {
    CHAMBER_HOT("chamber_hot"), COOLING_FAULT("cooling_fault"), OFFLINE("offline"), FAILSAFE("failsafe");

    companion object {
        fun fromCode(code: String) = entries.firstOrNull { it.code == code }
    }
}

data class StorageAlert(
    val id: String,
    val kind: StorageAlertKind,
    val open: Boolean,
    val createdAt: String,
    val chamberC: Double?,
    val coolingC: Double?,
    val upperC: Double?,
    val failsafeSeconds: Int?,
)

/** Backend's "move it to a nearby cold storage" figures for a lot kept without cooling (ADR-041). */
data class ColdStorageSuggestion(
    val name: String,
    val distanceKm: Double,
    val demo: Boolean,
    val market: String,
    val days: Int,
    val transportToStorage: Double,
    val storageCost: Double,
    val netRevenue: Double,
    val netWithout: Double,
    val gain: Double,
    val shelfLifeWithout: Int,
    val shelfLifeCold: Int,
    val estimate: Boolean,
)
