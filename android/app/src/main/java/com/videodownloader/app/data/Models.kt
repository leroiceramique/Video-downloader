package com.videodownloader.app.data

import kotlinx.serialization.Serializable

// ═══════════════════════════════════════════════════════════════
// نماذج البيانات — متوافقة تماماً مع عقود API تطبيق الويب
// (api/analyze · api/download · api/ad-reward · api/quota · api/job)
// ═══════════════════════════════════════════════════════════════

// ═══════════ التحليل ═══════════

@Serializable
data class AnalyzeBody(val url: String)

@Serializable
data class VideoFormat(
    val kind: String = "video",      // "video" | "audio"
    val label: String = "",          // "720p" أو "MP3 320"
    val height: Int? = null,
    val abr: Int? = null,
    val ext: String = "mp4",
    val sizeBytes: Long? = null,
    val selector: String = ""        // معيار الخادم الداخلي — لا يُستخدم من العميل
)

@Serializable
data class VideoInfo(
    val id: String = "",
    val title: String = "",
    val durationSec: Long? = null,
    val thumbnail: String? = null,
    val uploader: String? = null,
    val platform: String = "",
    val isLive: Boolean = false,
    val formats: List<VideoFormat> = emptyList()
)

@Serializable
data class AnalyzeResponse(
    val ok: Boolean = false,
    val video: VideoInfo? = null,
    val demo: Boolean = false,       // نموذج المعاينة التجريبي (بيئة التطوير)
    val cached: Boolean = false,
    val demoReason: String? = null,
    val error: String? = null
)

// ═══════════ الحصة (محاولة مجانية كل 24 ساعة + مكافآت الإعلانات) ═══════════

@Serializable
data class Quota(
    val freeAvailable: Boolean = false,
    val extraAttempts: Int = 0,
    val totalAttempts: Int = 0,
    val canDownload: Boolean = false,
    val resetsAtMs: Long? = null,
    val adsWatchedToday: Int = 0
)

@Serializable
data class QuotaResponse(
    val ok: Boolean = false,
    val quota: Quota? = null,
    val error: String? = null
)

// ═══════════ بدء التحميل ═══════════

@Serializable
data class DownloadRequest(
    val url: String,
    val kind: String,                // "video" | "audio"
    val height: Int? = null,         // للفيديو: 360/480/720/1080
    val abr: Int? = null,            // للصوت: 320/128
    val title: String? = null,
    val formatLabel: String? = null,
    val demo: Boolean? = null,
    val deviceId: String
)

/** استجابة بدء التحميل — تشمل حقلي النجاح (jobId) والفشل (needAd=402) */
@Serializable
data class DownloadStartResponse(
    val ok: Boolean = false,
    val jobId: String? = null,
    val position: Int? = null,
    val needAd: Boolean = false,
    val error: String? = null,
    val quota: Quota? = null
)

// ═══════════ حالة المهمة ═══════════

@Serializable
data class JobState(
    val id: String = "",
    val status: String = "queued",   // queued | downloading | processing | ready | delivered | error | canceled
    val progress: Int = 0,
    val speedText: String? = null,
    val etaText: String? = null,
    val position: Int? = null,
    val title: String? = null,
    val formatLabel: String? = null,
    val kind: String? = null,
    val sizeBytes: Long? = null,
    val fileName: String? = null,
    val error: String? = null
)

@Serializable
data class JobResponse(
    val ok: Boolean = false,
    val job: JobState? = null,
    val error: String? = null
)

// ═══════════ مكافأة الإعلان ═══════════

@Serializable
data class AdRewardRequest(val deviceId: String)

@Serializable
data class AdRewardResponse(
    val ok: Boolean = false,
    val quota: Quota? = null,
    val error: String? = null
)

@Serializable
data class CancelResponse(val ok: Boolean = false)

// ═══════════ استثناء موحّد برسائل عربية من الخادم ═══════════

class ApiException(message: String) : Exception(message)
