package com.videodownloader.app.data.repo

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import com.videodownloader.app.data.AdConfigResponse
import com.videodownloader.app.data.AdRewardResponse
import com.videodownloader.app.data.AdSessionRequest
import com.videodownloader.app.data.AdSessionResponse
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

// ═══════════════════════════════════════════════
// المستودع: كل اتصالات الخادم + حفظ الملف على الجهاز
// يطبّق نفس دورة تطبيق الويب:
// تحليل ← بدء تحميل (402 needAd؟) ← إعلان ← مكافأة ← إعادة المحاولة
// ═══════════════════════════════════════════════

class DownloaderRepository(
    private val context: Context,
    private val deviceId: String,
    private val baseUrlProvider: () -> String
) {

    private fun api(): ApiService = ApiClient.service(baseUrlProvider(), deviceId)

    // ═══════════ إعادة المحاولة مع backoff — مقاومة الإقلاع البارد ═══════════
    // خادم Render المجاني يحتاج ~50 ثانية عند الاستيقاظ؛ الفشل الشبكي
    // الوحيد (IOException) يعاد مرة واحدة بعد تأخير قصير — أخطاء الخادم
    // المنطقية (400/402/…) لا تُعاد لأنها إجابات نهائية.
    private suspend fun <T> withColdStartRetry(
        attempts: Int = 2,
        initialDelayMs: Long = 2000,
        call: suspend () -> T
    ): T {
        var delayMs = initialDelayMs
        var lastError: Exception? = null
        repeat(attempts) { index ->
            try {
                return call()
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                lastError = e
                if (index < attempts - 1) delay(delayMs)
                delayMs *= 2
            }
        }
        throw lastError ?: Exception("تعذر الاتصال بالخادم")
    }

    // ═══════════ التحليل ═══════════

    suspend fun analyze(url: String): AnalyzeResponse {
        val resp = withColdStartRetry { api().analyze(AnalyzeBody(url)) }
        return ApiClient.unwrap(resp)
    }

    // ═══════════ الحصة ═══════════

    suspend fun quota(): Quota {
        val resp = withColdStartRetry(attempts = 3, initialDelayMs = 1500) {
            api().quota(deviceId)
        }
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
        return try {
            val resp = withColdStartRetry { api().startDownload(request) }

            // 402 — نفدت المحاولات: المطلوب مشاهدة إعلان (ليس خطأ شبكة)
            if (resp.code() == 402) {
                val parsed = decodeErrorBody(resp.errorBody()?.string())
                return StartResult.NeedAd(parsed?.quota)
            }

            val body = ApiClient.unwrap(resp)
            if (body.ok && !body.jobId.isNullOrBlank()) {
                StartResult.Started(body.jobId!!, body.position ?: 0)
            } else {
                StartResult.Failed(body.error ?: "تعذر بدء التحميل")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            StartResult.Failed(e.message ?: "تعذر بدء التحميل")
        }
    }

    // ═══════════ إعدادات الإعلانات — تُسحب من الخادم دائماً ═══════════

    /**
     * إعدادات الإعلانات من الخادم (المزوّد + الكود + معرّف Start.io) —
     * null عند عدم التوفر أو فشل الاتصال. تُسحب عند الإقلاع مباشرة
     * فتحمل retry مع backoff ضد الإقلاع البارد لـ Render.
     */
    suspend fun adConfig(): AdConfigResponse? {
        return try {
            val resp = withColdStartRetry(attempts = 3, initialDelayMs = 1500) {
                api().adConfig()
            }
            if (resp.isSuccessful) resp.body() else null
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    /**
     * بدء جلسة مشاهدة إعلان — الخادم يسجّل لحظة البدء بساعته،
     * والمكافأة لن تُمنح لاحقاً إلا بجلسة صالحة وزمن مكتمل على الخادم.
     * يعيد الاستجابة كما هي — الفحص (ok/error) مسؤولية المستدعي.
     */
    suspend fun startAdSession(): AdSessionResponse {
        return try {
            val resp = api().startAdSession(AdSessionRequest(deviceId))
            if (resp.isSuccessful) {
                resp.body() ?: AdSessionResponse(ok = false, error = "استجابة فارغة من الخادم")
            } else {
                val parsed = decodeAdError(resp.errorBody()?.string())
                AdSessionResponse(
                    ok = false,
                    error = parsed?.error ?: "لا يوجد إعلان متاح حالياً، حاول بعد قليل (${resp.code()})"
                )
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            AdSessionResponse(ok = false, error = "تعذر الاتصال بالخادم — أعد المحاولة")
        }
    }

    /** يعيد الاستجابة كما هي — الفحص (ok/error) مسؤولية المستدعي */
    suspend fun claimAdReward(sessionId: String): AdRewardResponse {
        return try {
            val resp = api().claimAdReward(
                com.videodownloader.app.data.AdRewardRequest(
                    deviceId = deviceId,
                    sessionId = sessionId
                )
            )
            // 403: جلسة غير صالحة/زمن غير مكتمل · 429: فاصل أو سقف — جسم عربي قابل للقراءة
            if (!resp.isSuccessful) {
                val parsed = decodeAdError(resp.errorBody()?.string())
                return parsed ?: AdRewardResponse(
                    ok = false,
                    error = "تعذر التحقق من المكافأة (${resp.code()})"
                )
            }
            resp.body()
                ?: AdRewardResponse(ok = false, error = "استجابة فارغة من الخادم")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            AdRewardResponse(ok = false, error = "تعذر الاتصال بالخادم — أعد المحاولة")
        }
    }

    // ═══════════ متابعة حالة المهمة حتى النهاية ═══════════

    suspend fun pollJob(jobId: String, onState: (JobState) -> Unit): JobState {
        val deadline = System.currentTimeMillis() + 15 * 60_000L
        var polls = 0
        var ioErrors = 0
        var lastSnapshot = ""
        var lastChangeAt = System.currentTimeMillis()
        while (System.currentTimeMillis() < deadline) {
            if (!coroutineContext.isActive) throw ApiException("أُلغيت العملية")
            // انقطاع شبكة عابر أثناء الاستطلاع لا يجب أن يُجهِل المهمة —
            // نكرّر حتى حد معقول، والمهلة الكلية تظل الحارس النهائي
            val body = try {
                ApiClient.unwrap(api().jobStatus(jobId))
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.io.IOException) {
                ioErrors += 1
                if (ioErrors >= 12) throw ApiException("الشبكة غير مستقرة — تحقق من الاتصال وأعد المحاولة")
                delay(1500)
                continue
            }
            ioErrors = 0
            val job = body.job ?: throw ApiException(body.error ?: "المهمة غير موجودة")
            onState(job)
            // ═══ مراقب التوقف ═══
            // أي تغير (حالة/تقدم/موقع) يجدد المؤقت؛ ثبات تام لدقيقتين =
            // الخادم عالق فعلاً — نُلغي المهمة (استرجاع المحاولة إن كانت
            // في الطابور) ونطّلع المستخدم من الانتظار اللانهائي
            val snap = "${job.status}|${job.progress}|${job.position}"
            if (snap != lastSnapshot) {
                lastSnapshot = snap
                lastChangeAt = System.currentTimeMillis()
            } else if (System.currentTimeMillis() - lastChangeAt > 120_000L) {
                runCatching { cancelJob(jobId) }
                throw ApiException(
                    "توقف التحميل على الخادم لأكثر من دقيقتين — أعد المحاولة " +
                        "(فشل المهمة يسترجع محاولتك تلقائياً)"
                )
            }
            when (job.status) {
                "ready", "delivered" -> return job
                // الخادم يستخدم «failed» عند فشل المهمة (و«error» احتياطاً) —
                // قبل الإصلاح كان التطبيق ينتظر 15 دقيقة ثم «انتهت المهلة»
                "error", "failed" -> throw ApiException(
                    job.error ?: "فشل التحميل على الخادم — أُعيدت محاولتك تلقائياً"
                )
                "canceled" -> throw ApiException("أُلغيت المهمة")
            }
            polls += 1
            // استطلاع سريع في البداية (استجابة فورية) ثم أهدأ لتوفير البطارية
            delay(if (polls <= 10) 1000L else 1600L)
        }
        throw ApiException("انتهت مهلة الانتظار — أعد المحاولة")
    }

    suspend fun cancelJob(jobId: String) {
        runCatching { api().cancelJob(jobId) }
    }

    // ═══════════ حفظ الملف عبر نظام التحميل في أندرويد ═══════════

    data class SaveHandle(val dmId: Long, val fileName: String)

    /**
     * حفظ عبر DownloadManager (الطريقة الأساسية — إشعارات نظام + استكمال تلقائي).
     * attempt ≥ 2 يستعمل اسماً مختلفاً — لأن فشل سابق قد يترك ملفاً جزئياً
     * وDownloadManager يفشل عند وجود الملف مسبقاً.
     */
    fun enqueueSave(jobId: String, kind: String, fileName: String?, attempt: Int = 1): SaveHandle {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        val base = sanitizeFileName(fileName ?: "video-downloader")
        val dot = base.lastIndexOf('.')
        val ext = if (dot > 0) base.substring(dot + 1) else if (kind == "audio") "mp3" else "mp4"
        val stem = if (dot > 0) base.substring(0, dot) else base
        val safeName = if (attempt <= 1) "$stem.$ext" else "$stem($attempt).$ext"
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

    data class SaveProgress(
        val status: Int, val percent: Int, val localUri: String?,
        val reason: Int = 0, val bytes: Long = 0L
    )

    /** السبب الرقمي لتعلّق نقل الملف من الخادم — يُترجم في dmReasonText إلى رسالة عربية واضحة */
    val SAVE_STALL_REASON = 9901

    /** 90 ثانية بلا بايت واحد يتحرك = DownloadManager معلّق فعلاً (انتظار شبكة غير مقاسة، قيود المصنّع، تراجعات إعادة المحاولة) */
    val SAVE_STALL_MS = 90_000L

    /** مراقبة تقدّم حفظ الملف في مجلد التنزيلات — مع مراقب توقف ضد البقاء اللانهائي */
    fun observeSave(dmId: Long) = flow {
        val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
        var missingPolls = 0
        // ═══ مراقب التوقف — السبب المُثبت لعالق «جاري حفظ الملف على الجهاز» ═══
        // DownloadManager قد يبقى PENDING/PAUSED/RUNNING دون نقل أي بايت
        // (انتظار شبكة غير مقاسة بقرار النظام، قيود المصنّع، تراجعات إعادة
        // المحاولة الطويلة) — والمراقبة السابقة لم تكن تنتهي أبداً في هذه
        // الحالة، فلا يُطلق الحفظ البديل اليدوي ويبقى المستخدم عالقاً للأبد.
        // الآن: أي بايت يتحرك يعيد العدّاد، وجمود كامل 90 ثانية = فشل واضح
        // يفتح الطريق لإعادة المحاولة ثم الحفظ البديل اليدوي.
        var lastBytes = -1L
        var lastChange = System.currentTimeMillis()
        while (true) {
            var status = DownloadManager.STATUS_PENDING
            var percent = 0
            var uri: String? = null
            var reason = 0
            var bytesNow = 0L
            var found = false
            val cursor: Cursor? = dm.query(DownloadManager.Query().setFilterById(dmId))
            cursor?.use {
                if (it.moveToFirst()) {
                    found = true
                    missingPolls = 0
                    status = it.getInt(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
                    )
                    reason = it.getInt(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON)
                    )
                    val total = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    )
                    bytesNow = it.getLong(
                        it.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    )
                    if (total > 0) {
                        percent = ((bytesNow * 100) / total).toInt().coerceIn(0, 100)
                    }
                    if (status == DownloadManager.STATUS_SUCCESSFUL) {
                        uri = it.getString(
                            it.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
                        )
                    }
                }
            }
            if (!found) {
                missingPolls += 1
                if (missingPolls >= 5) {
                    emit(SaveProgress(DownloadManager.STATUS_FAILED, percent, null, 0))
                    return@flow
                }
            }
            if (bytesNow != lastBytes) {
                lastBytes = bytesNow
                lastChange = System.currentTimeMillis()
            } else if (
                status != DownloadManager.STATUS_SUCCESSFUL &&
                status != DownloadManager.STATUS_FAILED &&
                System.currentTimeMillis() - lastChange > SAVE_STALL_MS
            ) {
                emit(
                    SaveProgress(
                        DownloadManager.STATUS_FAILED, percent, null,
                        SAVE_STALL_REASON, bytesNow
                    )
                )
                return@flow
            }
            emit(SaveProgress(status, percent, uri, reason, bytesNow))
            if (status == DownloadManager.STATUS_SUCCESSFUL ||
                status == DownloadManager.STATUS_FAILED
            ) return@flow
            delay(2000)
        }
    }

    /** إزالة إدخال DownloadManager العالق أو الفاشل — لا يبقى في مركز التنزيلات يتعارض لاحقاً */
    fun cancelSave(dmId: Long) {
        runCatching {
            val dm = context.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
            dm.remove(dmId)
        }
    }

    /** ترجمة سبب فشل DownloadManager إلى رسالة عربية دقيقة */
    fun dmReasonText(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE ->
            "مساحة التخزين ممتلئة — احرر بعض المساحة ثم أعد المحاولة"
        DownloadManager.ERROR_FILE_ALREADY_EXISTS ->
            "الملف موجود مسبقاً في مجلد التنزيلات"
        DownloadManager.ERROR_FILE_ERROR,
        DownloadManager.ERROR_DEVICE_NOT_FOUND ->
            "تعذر الكتابة إلى التخزين — تحقق من بطاقة الذاكرة"
        DownloadManager.ERROR_UNHANDLED_HTTP_CODE,
        DownloadManager.ERROR_HTTP_DATA_ERROR ->
            "الخادم لم يسلّم الملف — سيجرب التطبيق طريقة بديلة تلقائياً"
        DownloadManager.ERROR_CANNOT_RESUME ->
            "انقطع التحميل ولم يستكمل — أعد المحاولة"
        SAVE_STALL_REASON ->
            "توقف نقل الملف من الخادم — سيجرب التطبيق طريقة بديلة تلقائياً"
        DownloadManager.ERROR_TOO_MANY_REDIRECTS ->
            "خطأ في توجيه الخادم — أعد المحاولة لاحقاً"
        1010 -> /* DownloadManager.ERROR_BLOCKED غير مُصدّر في SDK */
            "التحميل محجوب من إعدادات الجهاز"
        else -> "فشل حفظ الملف على الجهاز — أعد المحاولة"
    }

    // ═══════════ حفظ بديل يدوي — يعمل حتى لو فشل DownloadManager نهائياً ═══════════

    /**
     * تحميل مباشر بـ HttpURLConnection + استكمال Range من ملف جزئي سابق،
     * ثم الحفظ في مجلد Download/VideoDownloader عبر MediaStore (أندرويد 10+)
     * أو مجلد التطبيق الخاص (أقدم — دون أذونات).
     * يعيد URI المحفوظ نصاً عند النجاح أو رسالة خطأ عربية عند الفشل.
     */
    suspend fun manualSave(
        jobId: String,
        kind: String,
        fileName: String?,
        onProgress: (Int) -> Unit
    ): Result<String> = withContext(Dispatchers.IO) {
        val safeName = sanitizeFileName(fileName ?: "video-downloader")
        val url = "${baseUrlProvider().trimEnd('/')}/api/file/$jobId"
        val partFile = File(context.cacheDir, "manual_$jobId.part")
        var lastError = "تعذر الاتصال بالخادم"

        for (attempt in 1..3) {
            try {
                val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 40_000
                    setRequestProperty("X-Device-Id", deviceId)
                    if (partFile.exists() && partFile.length() > 0) {
                        setRequestProperty("Range", "bytes=${partFile.length()}-")
                    }
                }
                val code = conn.responseCode
                if (code == 416) {
                    partFile.delete()
                    conn.disconnect()
                    lastError = "إعادة التحميل من البداية…"
                    continue
                }
                if (code !in 200..299 && code != 206) {
                    lastError = when (code) {
                        404 -> "الملف لم يعد متاحاً على الخادم — أعد التحليل والتحميل"
                        410 -> "انتهت صلاحية الملف — أعد التحليل والتحميل"
                        else -> "الخادم رد برمز $code — أعد المحاولة"
                    }
                    conn.disconnect()
                    continue
                }
                val resuming = code == 206
                val existingBytes = if (resuming) partFile.length() else 0L
                val contentLen = conn.contentLengthLong
                val expectedTotal = if (contentLen > 0) existingBytes + contentLen else -1L
                val input = BufferedInputStream(conn.inputStream, 64 * 1024)
                val output = FileOutputStream(partFile, resuming)
                var written = existingBytes
                val buffer = ByteArray(64 * 1024)
                input.use { ins ->
                    output.use { outs ->
                        while (true) {
                            if (!coroutineContext.isActive) {
                                throw CancellationException("أُلغيت العملية")
                            }
                            val read = ins.read(buffer)
                            if (read < 0) break
                            outs.write(buffer, 0, read)
                            written += read
                            if (expectedTotal > 0) {
                                onProgress(((written * 100) / expectedTotal).toInt().coerceIn(0, 99))
                            }
                        }
                    }
                }
                if (expectedTotal > 0 && written < expectedTotal) {
                    lastError = "انقطع نقل الملف — أعد المحاولة"
                    continue
                }
                conn.disconnect()

                // الملف مكتمل في cache — نقله إلى مكان نهائي مرئي للمستخدم
                val finalUri = saveToPublicDownloads(partFile, safeName, kind)
                partFile.delete()
                onProgress(100)
                return@withContext Result.success(finalUri)
            } catch (e: CancellationException) {
                return@withContext Result.failure(e)
            } catch (e: Exception) {
                lastError = if (partFile.length() > 0) "انقطع الاتصال — سيُستكمل تلقائياً" else "تعذر الاتصال بالخادم"
            }
            delay(2000)
        }
        Result.failure(Exception(lastError))
    }

    /** نقل الملف المكتمل إلى Download/VideoDownloader (MediaStore على 10+، مجلد التطبيق قبلها) */
    private fun saveToPublicDownloads(partFile: File, name: String, kind: String): String {
        val mime = if (kind == "audio") "audio/mpeg" else "video/mp4"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/VideoDownloader")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values)
                ?: throw Exception("تعذر إنشاء الملف في مجلد التنزيلات")
            resolver.openOutputStream(uri)?.use { outs ->
                partFile.inputStream().use { it.copyTo(outs) }
            } ?: throw Exception("تعذر فتح الملف للكتابة")
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
            return uri.toString()
        }
        // أندرويد 9 وأقدم — مجلد التطبيق الخاص (بلا أذونات ولا تعارض)
        val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "VideoDownloader")
        dir.mkdirs()
        val dest = File(dir, name)
        partFile.copyTo(dest, overwrite = true)
        return Uri.fromFile(dest).toString()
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
