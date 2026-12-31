package com.videodownloader.app.data

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlin.math.roundToLong
import kotlin.math.roundToInt

// ═══════════════════════════════════════════════════════════════
// مسلسلات أرقام متسامحة — تقبل int أو float أو نصاً رقمياً
// الخادم كان يرسل progress كرقم عائم (مثل 35.8) بينما يتوقع النموذج
// عدداً صحيحاً، فينهار تحليل JSON بالكامل برسالة:
//   Unexpected JSON token at offset …: Unexpected symbol '.' in
//   numeric literal at path: $.job.progress
// هذه المسلسلات تحوّل الأرقام بأمان بدلاً من الانهيار
// ═══════════════════════════════════════════════════════════════

object TolerantInt : KSerializer<Int> {
    override val descriptor = PrimitiveSerialDescriptor("TolerantInt", PrimitiveKind.INT)
    override fun deserialize(decoder: Decoder): Int = when (decoder) {
        is JsonDecoder -> when (val el = decoder.decodeJsonElement()) {
            is JsonPrimitive -> el.content.toDoubleOrNull()?.roundToInt() ?: 0
            else -> 0
        }
        else -> decoder.decodeInt()
    }
    override fun serialize(encoder: Encoder, value: Int) = encoder.encodeInt(value)
}

object TolerantLong : KSerializer<Long> {
    override val descriptor = PrimitiveSerialDescriptor("TolerantLong", PrimitiveKind.LONG)
    override fun deserialize(decoder: Decoder): Long = when (decoder) {
        is JsonDecoder -> when (val el = decoder.decodeJsonElement()) {
            is JsonPrimitive -> el.content.toDoubleOrNull()?.roundToLong() ?: 0L
            else -> 0L
        }
        else -> decoder.decodeLong()
    }
    override fun serialize(encoder: Encoder, value: Long) = encoder.encodeLong(value)
}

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
    @Serializable(with = TolerantInt::class) val height: Int? = null,
    @Serializable(with = TolerantInt::class) val abr: Int? = null,
    val ext: String = "mp4",
    @Serializable(with = TolerantLong::class) val sizeBytes: Long? = null,
    val selector: String = ""        // معيار الخادم الداخلي — لا يُستخدم من العميل
)

@Serializable
data class VideoInfo(
    val id: String = "",
    val title: String = "",
    @Serializable(with = TolerantLong::class) val durationSec: Long? = null,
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
    @Serializable(with = TolerantInt::class) val extraAttempts: Int = 0,
    @Serializable(with = TolerantInt::class) val totalAttempts: Int = 0,
    val canDownload: Boolean = false,
    @Serializable(with = TolerantLong::class) val resetsAtMs: Long? = null,
    @Serializable(with = TolerantInt::class) val adsWatchedToday: Int = 0,
    // الثواني المتبقية قبل السماح بإعلان جديد — حقيقة الخادم (UTC) بدل العدّاد المحلي
    @Serializable(with = TolerantInt::class) val secondsUntilNextAd: Int? = null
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
    val abr: Int? = null,            // للصوت: 320/192/128
    val title: String? = null,
    val formatLabel: String? = null,
    val demo: Boolean? = null,
    // تحميل بدون علامة مائية — تيك توك عبر مسار tikwm السريع على الخادم
    val nowm: Boolean? = null,
    val deviceId: String
)

/** استجابة بدء التحميل — تشمل حقلي النجاح (jobId) والفشل (needAd=402) */
@Serializable
data class DownloadStartResponse(
    val ok: Boolean = false,
    val jobId: String? = null,
    @Serializable(with = TolerantInt::class) val position: Int? = null,
    val needAd: Boolean = false,
    val error: String? = null,
    val quota: Quota? = null
)

// ═══════════ حالة المهمة ═══════════

@Serializable
data class JobState(
    val id: String = "",
    val status: String = "queued",   // queued | downloading | processing | ready | delivered | error | canceled
    @Serializable(with = TolerantInt::class) val progress: Int = 0,
    val speedText: String? = null,
    val etaText: String? = null,
    @Serializable(with = TolerantInt::class) val position: Int? = null,
    val title: String? = null,
    val formatLabel: String? = null,
    val kind: String? = null,
    @Serializable(with = TolerantLong::class) val sizeBytes: Long? = null,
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
// المسارات:
//   1) AdMob حقيقي → خوادم Google تستدعي /api/admob/ssv بعد التحقق
//      من التوقيع الرقمي — العميل لا يستدعي ad-reward في هذا المسار أبداً.
//   2) S2S Postback من الشبكة الإعلانية → /api/ads/postback بتوقيع
//      HMAC خادمي — المكافأة تُمنح مباشرة، والمطالبة اللاحقة بالجلسة
//      تعيد النتيجة نفسها (alreadyGranted) بلا منح مزدوج.
//   3) إعلان ويب / Start.io → هذا الطلب يتطلب جلسة صالحة من
//      POST /api/ads/session وزمن مشاهدة مقاس بساعة الخادم —
//      لا جلسة = لا منح (العدّاد المحايد أُلغي).
@Serializable
data class AdRewardRequest(
    val deviceId: String,
    val sessionId: String? = null
)

@Serializable
data class AdRewardResponse(
    val ok: Boolean = false,
    val quota: Quota? = null,
    val alreadyGranted: Boolean = false,
    val error: String? = null
)

@Serializable
data class CancelResponse(val ok: Boolean = false)

// ═══════════ إعدادات الإعلانات — كلها من الخادم حصراً ═══════════

/** استجابة GET /api/ads/config — المزوّد والكود والمدة قرار الخادم */
@Serializable
data class AdConfigResponse(
    val ok: Boolean = false,
    val available: Boolean = false,
    // المزوّد النشط — قرار الخادم حصراً: startio | webview | admob | disabled
    val provider: String = "disabled",
    @Serializable(with = TolerantInt::class) val durationSec: Int = 0,
    val code: String? = null,
    // معرّف تطبيق Start.io — ليس سراً؛ يلزم لتهيئة SDK عند provider=startio
    val startioAppId: String? = null,
    @Serializable(with = TolerantInt::class) val dailyCap: Int = 0,
    val error: String? = null
)

/** طلب بدء جلسة مشاهدة — الخادم يسجّل لحظة البدء بساعته */
@Serializable
data class AdSessionRequest(
    val deviceId: String,
    // هل يستطيع العميل عرض إعلان SDK جاهز؟ false = طلب بديل الويب صراحةً —
    // الخادم يمنح جلسة ويب فقط إن كان كود إعلان ويب مُعداً لديه، وإلا فلا جلسة
    val sdkReady: Boolean = true
)

/** استجابة POST /api/ads/session — المكافأة لن تُمنح بدونها */
@Serializable
data class AdSessionResponse(
    val ok: Boolean = false,
    val sessionId: String? = null,
    @Serializable(with = TolerantInt::class) val durationSec: Int = 0,
    // مزوّد الجلسة — قرار الخادم لحظة الإنشاء
    val provider: String? = null,
    // بيانات الإعلان من الخادم حصراً — كود/رابط الشبكة الويبية (provider=webview)
    val code: String? = null,
    // رابط S2S Postback الموقّع للشبكة الإعلانية (اختياري — عند ضبط AD_S2S_SECRET)
    val s2sUrl: String? = null,
    val error: String? = null
)

// ═══════════ التحديث اليدوي داخل التطبيق ═══════════

/** استجابة GET /api/version — معلومات أحدث إصدار متاح على الخادم */
@Serializable
data class AppVersionInfo(
    val ok: Boolean = false,
    @Serializable(with = TolerantInt::class) val versionCode: Int = 0,
    val versionName: String = "",
    @Serializable(with = TolerantInt::class) val minVersionCode: Int = 0,
    val notes: String = "",
    val updatedAt: String = "",
    val apkUrl: String = "",
    val error: String? = null
)

/** حالة مخزن التحديث على الخادم — GET /api/admin/apk-ingest */
@Serializable
data class ApkStoreStatus(
    val ok: Boolean = false,
    val exists: Boolean = false,
    @Serializable(with = TolerantLong::class) val size: Long? = null,
    val sha: String? = null,
    val error: String? = null
)

/** استجابة رفع APK للتخزين الذاتي — POST /api/admin/apk-ingest */
@Serializable
data class ApkSeedResponse(
    val ok: Boolean = false,
    @Serializable(with = TolerantLong::class) val size: Long? = null,
    val sha: String? = null,
    val error: String? = null
)

// ═══════════ استثناء موحّد برسائل عربية من الخادم ═══════════

class ApiException(message: String) : Exception(message)
