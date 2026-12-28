package com.videodownloader.app.data.api

import com.videodownloader.app.data.ApiException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

// ═══════════════════════════════════════════════════════════════
// عميل الشبكة — يُبنى ديناميكياً حسب عنوان الخادم القابل للتعديل
// من شاشة الإعدادات، ويضيف ترويسة معرّف الجهاز لكل الطلبات
// ═══════════════════════════════════════════════════════════════

object ApiClient {

    val json: Json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Volatile
    private var cached: Pair<String, ApiService>? = null

    /** يعيد خدمة Retrofit مخبأة حسب عنوان الخادم */
    fun service(baseUrl: String, deviceId: String): ApiService {
        val normalized = if (baseUrl.endsWith('/')) baseUrl else "$baseUrl/"
        cached?.let { (url, svc) -> if (url == normalized) return svc }
        val client = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)   // التحليل قد يستغرق حتى 45 ثانية
            .writeTimeout(30, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val request = chain.request().newBuilder()
                    .header("X-Device-Id", deviceId)
                    .header("Accept", "application/json")
                    .build()
                chain.proceed(request)
            }
            .build()

        val retrofit = Retrofit.Builder()
            .baseUrl(normalized)
            .client(client)
            .addConverterFactory(
                json.asConverterFactory("application/json; charset=utf-8".toMediaType())
            )
            .build()

        val service = retrofit.create(ApiService::class.java)
        cached = normalized to service
        return service
    }

    /**
     * فك استجابة Retrofit: عند رموز الخطأ (400/402/429/…) يقرأ
     * رسالة الخادم العربية من errorBody ثم يرمي استثناء موحّداً.
     */
    suspend fun <T> unwrap(response: Response<T>): T {
        if (response.isSuccessful) {
            return response.body() ?: throw ApiException("استجابة فارغة من الخادم")
        }
        throw ApiException(readError(response))
    }

    /** استخراج حقل error من جسم الخطأ دون معرفة نوع T */
    private suspend fun <T> readError(response: Response<T>): String {
        val raw = try {
            response.errorBody()?.string()
        } catch (_: Exception) {
            null
        }
        if (raw.isNullOrBlank()) return "خطأ من الخادم (${response.code()})"
        return try {
            val obj = json.parseToJsonElement(raw).jsonObject
            obj["error"]?.jsonPrimitive?.content ?: "خطأ من الخادم (${response.code()})"
        } catch (_: Exception) {
            "خطأ من الخادم (${response.code()})"
        }
    }
}
