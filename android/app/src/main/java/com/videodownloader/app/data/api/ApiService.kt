package com.videodownloader.app.data.api

import com.videodownloader.app.data.AdConfigResponse
import com.videodownloader.app.data.AdRewardRequest
import com.videodownloader.app.data.AdRewardResponse
import com.videodownloader.app.data.AdSessionRequest
import com.videodownloader.app.data.AdSessionResponse
import com.videodownloader.app.data.AnalyzeBody
import com.videodownloader.app.data.AnalyzeResponse
import com.videodownloader.app.data.CancelResponse
import com.videodownloader.app.data.DownloadRequest
import com.videodownloader.app.data.DownloadStartResponse
import com.videodownloader.app.data.JobResponse
import com.videodownloader.app.data.QuotaResponse
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

// ═══════════════════════════════════════════════════════════════
// نقاط النهاية — نفس واجهة تطبيق الويب حرفياً
// كل النقاط تعيد Response<T> للتمييز بين نجاح 200 وأخطاء
// 400/402/429/503 وقراءة رسالة الخادم العربية من errorBody
// ═══════════════════════════════════════════════════════════════

interface ApiService {

    /** تحليل الرابط واستخراج الجودات المتاحة */
    @POST("api/analyze")
    suspend fun analyze(@Body body: AnalyzeBody): Response<AnalyzeResponse>

    /**
     * بدء التحميل: يستهلك محاولة أو يعيد 402 needAd عند نفاد المحاولات
     */
    @POST("api/download")
    suspend fun startDownload(@Body body: DownloadRequest): Response<DownloadStartResponse>

    /**
     * مكافأة إعلان الويب البديل — تتطلب جلسة من POST api/ads/session.
     * ملاحظة: مكافأة AdMob الحقيقية لا تمر هنا — خوادم Google تستدعي
     * GET api/admob/ssv مباشرة بعد التحقق من التوقيع الرقمي.
     */
    @POST("api/ad-reward")
    suspend fun claimAdReward(@Body body: AdRewardRequest): Response<AdRewardResponse>

    /** إعدادات إعلان الويب البديل — تُسحب من الخادم دائماً */
    @GET("api/ads/config")
    suspend fun adConfig(): Response<AdConfigResponse>

    /** بدء جلسة مشاهدة — الخادم يقرّر التوفر ويسجّل لحظة البدء بساعته */
    @POST("api/ads/session")
    suspend fun startAdSession(@Body body: AdSessionRequest): Response<AdSessionResponse>

    /** حالة محاولات الجهاز */
    @GET("api/quota")
    suspend fun quota(@Query("deviceId") deviceId: String): Response<QuotaResponse>

    /** حالة المهمة: progress / speed / eta / position */
    @GET("api/job/{id}")
    suspend fun jobStatus(@Path("id") jobId: String): Response<JobResponse>

    /** إلغاء مهمة في الطابور */
    @DELETE("api/job/{id}")
    suspend fun cancelJob(@Path("id") jobId: String): Response<CancelResponse>
}
