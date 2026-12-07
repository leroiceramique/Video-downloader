package com.videodownloader.app.data.repo

import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Environment
import com.videodownloader.app.data.AdRewardResponse
import com.videodownloader.app.data.AnalyzeBody
import com.videodownloader.app.data.AnalyzeResponse
import com.videodownloader.app.data.ApiException
import com.videodownloader.app.data.DownloadRequest
import com.videodownloader.app.data.DownloadStartResponse
import com.videodownloader.app.data.JobState
import com.videodownloader.app.data.Quota
import com.videodownloader.app.data.api.ApiClient
import com.videodownloader.app.data.api.ApiService
import com.videodownloader.app.util.sanitizeFileName
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

// ═══════════════════════════════════════════════════════════════
// المستودع: كل اتصالات الخادم + حفظ الملف على الجهاز
// يطبّق نفس دورة تطبيق الويب:
// تحليل ← بدء تحميل (402 needAd؟) ← إعلان ← مكافأة ← إعادة المحاولة
// ═══════════════════════════════════════════════════════════════

class DownloaderRepository(
    private val context: Context,
    private val deviceId: String,
    private val baseUrlProvider: () -> String
) {

    private fun api(): ApiService = ApiClient.service(baseUrlProvider(), deviceId)

    // ═══════════ التحليل ═══════════

    suspend fun analyze(url: String): AnalyzeResponse {
        val resp = api().analyze(AnalyzeBody(url))
        return ApiClient.unwrap(resp)
    }

    // ═══════════ الحصة ═══════════

    suspend fun quota(): Quota {
        val resp = api().quota(deviceId)
        val body = ApiClient.unwrap(resp)
        return body.quota ?: throw ApiException("تعذر جلب حالة المحاولات")
    }

    // ═══════════ بدء التحميل — ثلاث نتائج ممكنة ═══════════

    sealed class StartResult {
        data class Started(val jobId: String, val position: Int) : StartResult()
        data class NeedAd(val quota: Quota?) : StartResult()
        data class Failed(val message: String) : StartResult()
    }

    suspend fun startDownload(request: DownloadRequest): StartResult {
        val resp = api().startDownload(request)

        // 402 — نفدت المحاولات: المطلوب مشاهدة إعلان (ليس خطأ شبكة)
        if (resp.code() == 402) {
            val parsed = decodeErrorBody(resp.errorBody()?.string())
            return StartResult.NeedAd(parsed?.quota)
        }

        return try {
            val body = ApiClient.unwrap(resp)
            if (body.ok && !body.jobId.isNullOrBlank()) {
                StartResult.Started(body.jobId!!, body.position ?: 0)
            } else {
                StartResult.Failed(body.error ?: "تعذر بدء التحميل")
            }
        } catch (e: Exception) {
            StartResult.Failed(e.message ?: "تعذر بدء التحميل")
        }
    }

    // ═══════════ مكافأة الإعلان ═══════════

    /** يعيد الاستجابة كما هي — الفحص (ok/error) مسؤولية المستدعي */
    suspend fun claimAdReward(): AdRewardResponse {
        val resp = api().claimAdReward(
            com.videodownloader.app.data.AdRewardRequest(deviceId)
        )
        // 429: فاصل زمني بين الإعلانات أو بلوغ السقف اليومي — جسم عربي قابل للقراءة
        if (!resp.isSuccessful) {
            val parsed = decodeAdError(resp.errorBody()?.string())
            return parsed ?: AdRewardResponse(
                ok = false,
                error = "تعذر التحقق من المكافأة (${resp.code()})"
            )
        }
        return resp.body()
            ?: AdRewardResponse(ok = false, error = "استجابة فارغة من الخادم")
    }

    // ═══════════ متابعة حالة المهمة حتى النهاية ═══════════

    suspend fun pollJob(jobId: String, onState: (JobState) -> Unit): JobState {
        val deadline = System.currentTimeMillis() + 15 * 60_000L
        while (System.currentTimeMillis() < deadline) {
            if (!coroutineContext.isActive) throw ApiException("أُلغيت العملية")
            val body = ApiClient.unwrap(api().jobStatus(jobId))
            val job = body.job ?: throw ApiException(body.error ?: "المهمة غير موجودة")
            onState(job)
            when (job.status) {
                "ready", "delivered" -> return job
                "error" -> throw ApiException(
                    job.error ?: "فشل التحميل على الخادم — أُعيدت محاولتك تلقائياً"
                )
                "canceled" -> throw ApiException("أُلغيت المهمة")
            }
            delay(1500)
        }
        throw ApiException("انتهت مهلة الانتظار — أعد المحاولة")
    }

    suspend fun cancelJob(jobId: String) {
        runCatching { api().cancelJob(jobId) }
    }

    // ═══════════ حفظ الملف عبر نظام التحميل في أندرويد ═══════════

    data class SaveHandle(val dmId: Long, val fileName: String)

    fun enqueueSave(jobId: String, kind: String, fileName: String?): SaveHandle {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val safeName = sanitizeFileName(fileName ?: "video-downloader")
        val url = "${baseUrlProvider().trimEnd('/')}/api/file/$jobId"
        val request = DownloadManager.Request(Uri.parse(url))
            .setTitle(safeName)
            .setDescription("محمّل الفيديو")
            .setMimeType(if (kind == "audio") "audio/mpeg" else "video/mp4")
            .setNotificationVisibility(
                DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
            )
            .setDestinationInExternalPublicDir(
                Environment.DIRECTORY_DOWNLOADS, "VideoDownloader/$safeName"
            )
            .addRequestHeader("X-Device-Id", deviceId)
            .setAllowedOverMetered(true)
            .setAllowedOverRoaming(true)
        return SaveHandle(dm.enqueue(request), safeName)
    }

    data class SaveProgress(val status: Int, val percent: Int, val localUri: String?)

    /** مراقبة تقدّم حفظ الملف في مجلد التنزيلات */
    fun observeSave(dmId: Long) = flow {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        while (true) {
            var status = DownloadManager.STATUS_PENDING
            var percent = 0
            var uri: String? = null
            val cursor: Cursor? = dm.query(DownloadManager.Query().setFilterById(dmId))
            cursor?.use {
                if (it.moveToFirst()) {
                    status = it.getInt(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                    )
                    val total = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    )
                    val done = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    )
                    if (total > 0) {
                        percent = ((done * 100) / total).toInt().coerceIn(0, 100)
                    }
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        uri = it.getString(
                            it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                        )
                    }
                }
            }
            emit(SaveProgress(status, percent, uri))
            if (status == DownloadManager.STATUS_SUCCESSFUL ||
                status == DownloadManager.STATUS_FAILED
            ) return@flow
            delay(2000)
        }
    }

    // ═══════════ أدوات خاصة ═══════════

    /** قراءة جسم خطأ 402 وتحويله لنموذج بدء التحميل */
    private fun decodeErrorBody(raw: String?): DownloadStartResponse? =
        raw?.let {
            runCatching {
                ApiClient.json.decodeFromString(DownloadStartResponse.serializer(), it)
            }.getOrNull()
        }

    private fun decodeAdError(raw: String?): AdRewardResponse? =
        raw?.let {
            runCatching {
                ApiClient.json.decodeFromString(AdRewardResponse.serializer(), it)
            }.getOrNull()
        }
}
