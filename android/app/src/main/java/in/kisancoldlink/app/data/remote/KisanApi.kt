package `in`.kisancoldlink.app.data.remote

import `in`.kisancoldlink.app.data.dto.AdvisoryDto
import `in`.kisancoldlink.app.data.dto.AdvisoryRequestDto
import `in`.kisancoldlink.app.data.dto.AlertDto
import `in`.kisancoldlink.app.data.dto.AlertEnvelopeDto
import `in`.kisancoldlink.app.data.dto.AlertUpdateDto
import `in`.kisancoldlink.app.data.dto.EnvelopeDto
import `in`.kisancoldlink.app.data.dto.IdentifyRequestDto
import `in`.kisancoldlink.app.data.dto.LiveMarketDto
import `in`.kisancoldlink.app.data.dto.LotSummaryDto
import `in`.kisancoldlink.app.data.dto.LotViewDto
import okhttp3.ResponseBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Streaming
import retrofit2.http.Url

/** The backend's /api/v1/mobile routes (backend/app/api/mobile.py). Base URL comes from BuildConfig. */
interface KisanApi {
    @POST("mobile/identify")
    suspend fun identify(@Body body: IdentifyRequestDto): EnvelopeDto<List<LotSummaryDto>>

    @GET("mobile/lots/{lotId}")
    suspend fun lot(@Path("lotId") lotId: String, @Header(TOKEN) token: String): EnvelopeDto<LotViewDto>

    @GET("mobile/lots/{lotId}/farmer")
    suspend fun farmer(@Path("lotId") lotId: String, @Header(TOKEN) token: String): EnvelopeDto<`in`.kisancoldlink.app.data.dto.FarmerDto>

    @POST("mobile/lots/{lotId}/new-lot")
    suspend fun newLot(@Path("lotId") lotId: String, @Body body: `in`.kisancoldlink.app.data.dto.NewLotRequestDto, @Header(TOKEN) token: String): EnvelopeDto<LotSummaryDto>

    @GET("mobile/lots/{lotId}/market")
    suspend fun liveMarket(@Path("lotId") lotId: String, @Query("mandi") mandi: String, @Header(TOKEN) token: String): EnvelopeDto<LiveMarketDto>

    @POST("mobile/lots/{lotId}/advisory")
    suspend fun advisory(@Path("lotId") lotId: String, @Body body: AdvisoryRequestDto, @Header(TOKEN) token: String): EnvelopeDto<AdvisoryDto>

    /** [path] is the backend-relative audio path from the advisory, e.g. "mobile/lots/<id>/audio/<key>". */
    @Streaming
    @GET
    suspend fun audio(@Url path: String, @Header(TOKEN) token: String): ResponseBody

    @GET("mobile/lots/{lotId}/alert")
    suspend fun alert(@Path("lotId") lotId: String, @Header(TOKEN) token: String): EnvelopeDto<AlertEnvelopeDto>

    @POST("mobile/lots/{lotId}/alert/{alertId}")
    suspend fun updateAlert(@Path("lotId") lotId: String, @Path("alertId") alertId: String, @Body body: AlertUpdateDto, @Header(TOKEN) token: String): EnvelopeDto<AlertDto>

    // Storage admin (existing admin endpoints, ADR-024/034)
    @GET("admin/device")
    suspend fun deviceStatus(@Header(ADMIN) password: String): EnvelopeDto<`in`.kisancoldlink.app.data.dto.DeviceStatusDto>

    @retrofit2.http.PUT("admin/device/control")
    suspend fun deviceControl(@Body body: `in`.kisancoldlink.app.data.dto.PumpControlDto, @Header(ADMIN) password: String): EnvelopeDto<`in`.kisancoldlink.app.data.dto.DeviceStatusDto>

    @GET("admin/device/alerts")
    suspend fun deviceAlerts(@Header(ADMIN) password: String): EnvelopeDto<`in`.kisancoldlink.app.data.dto.DeviceAlertsDto>

    @POST("admin/device/alerts/{id}/ack")
    suspend fun ackDeviceAlert(@Path("id") id: String, @Header(ADMIN) password: String): EnvelopeDto<`in`.kisancoldlink.app.data.dto.DeviceAlertDto>

    companion object {
        const val ADMIN = "X-Admin-Password"
        const val TOKEN = "X-Farmer-Token"
    }
}
