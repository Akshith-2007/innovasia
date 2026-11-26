package `in`.kisancoldlink.app.domain.repository

import `in`.kisancoldlink.app.domain.model.Advisory
import `in`.kisancoldlink.app.domain.model.AdvisoryStage
import `in`.kisancoldlink.app.domain.model.AppLanguage
import `in`.kisancoldlink.app.domain.model.FarmerLot
import `in`.kisancoldlink.app.domain.model.LivePrice
import `in`.kisancoldlink.app.domain.model.LotDetailResult
import `in`.kisancoldlink.app.domain.model.LotSession
import kotlinx.coroutines.flow.Flow

interface FarmerRepository {
    /** Admin-created lots whose farmer name AND mobile number both match. Never creates a lot. */
    suspend fun identify(name: String, phone: String): Result<List<FarmerLot>>
}

interface SessionRepository {
    val language: Flow<AppLanguage>
    val onboarded: Flow<Boolean>
    val session: Flow<LotSession?>
    val reminder: Flow<ReminderSettings>
    val role: Flow<`in`.kisancoldlink.app.domain.model.Role?>
    /** Storage-admin password, kept on this phone only (demo; ADR-034). */
    val adminPassword: Flow<String?>
    suspend fun saveAdmin(password: String)
    suspend fun clearAdmin()
    suspend fun setLanguage(language: AppLanguage)
    suspend fun setOnboarded()
    suspend fun saveSession(session: LotSession)
    suspend fun clearSession()
    suspend fun setReminder(settings: ReminderSettings)
}

data class ReminderSettings(val enabled: Boolean = false, val hour: Int = 7, val minute: Int = 0)

interface LotRepository {
    /** Fresh comparison from the backend; on network failure the last saved copy, flagged as cached. */
    suspend fun lotDetail(session: LotSession, forceRefresh: Boolean = false): Result<LotDetailResult>
    suspend fun livePrice(session: LotSession, mandi: String): Result<LivePrice?>
}

interface AdvisoryRepository {
    suspend fun prepare(session: LotSession, stage: AdvisoryStage, language: AppLanguage,
                        market: String? = null, offset: Int = 0): Result<Advisory>
    /** The last report that was prepared successfully, for replay without network. */
    suspend fun lastReport(session: LotSession, language: AppLanguage): Advisory?
}

/** Raithanna call alerts the admin sends from the portal (ADR-033). */
interface AlertRepository {
    suspend fun current(session: LotSession): Result<`in`.kisancoldlink.app.domain.model.CallAlert?>
    suspend fun report(session: LotSession, alertId: String, status: `in`.kisancoldlink.app.domain.model.AlertStatus): Result<Unit>
}

/** Cold-storage admin data (ESP32 chamber) through the existing /admin/device endpoints (ADR-024/034). */
interface StorageRepository {
    suspend fun login(password: String): Result<Unit>
    suspend fun status(password: String): Result<`in`.kisancoldlink.app.domain.model.StorageStatus>
    suspend fun alerts(password: String): Result<List<`in`.kisancoldlink.app.domain.model.StorageAlert>>
    suspend fun acknowledge(password: String, alertId: String): Result<Unit>
    suspend fun setPump(password: String, on: Boolean): Result<Unit>
}
