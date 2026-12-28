package com.videodownloader.app.ui

import android.app.DownloadManager
import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.videodownloader.app.DownloaderApp
import com.videodownloader.app.data.ApiException
import com.videodownloader.app.data.DownloadRequest
import com.videodownloader.app.data.JobState
import com.videodownloader.app.data.Quota
import com.videodownloader.app.data.VideoFormat
import com.videodownloader.app.data.VideoInfo
import com.videodownloader.app.data.local.HistoryDb
import com.videodownloader.app.data.local.HistoryItem
import com.videodownloader.app.data.repo.DownloaderRepository
import com.videodownloader.app.util.extractUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// ═══════════════════════════════════════════════════════
// ViewModel الرئيسي — آلة الحالات الكاملة لدورة التحميل:
//
//   تحليل ← اختيار جودة ← بدء تحميل
//     ├─ 200: متابعة المهمة ← حفظ في مجلد التنزيلات ← سجل
//     ├─ 402 needAd: إعلان ← مكافأة ← إعادة المحاولة تلقائياً
//     └─ خطأ: رسالة عربية + تحديث الحصة
// ═══════════════════════════════════════════════════════

// ═══════════ حالة التحليل ═══════════

sealed interface AnalyzeState {
    data object Idle : AnalyzeState
    data class Loading(val url: String) : AnalyzeState
    data class Ready(
        val info: VideoInfo,
        val demo: Boolean,
        val demoReason: String?,
        val fromCache: Boolean
    ) : AnalyzeState

    data class Failed(val message: String) : AnalyzeState
}

// ═══════════ حالة مهمة التحميل ═══════════

sealed interface JobPhase {
    data object None : JobPhase
    data class Queued(val position: Int) : JobPhase
    data class Downloading(val progress: Int, val speedText: String?, val etaText: String?) : JobPhase
    data class Saving(val percent: Int) : JobPhase
    data class Done(val fileName: String?, val fileUri: String?) : JobPhase
    data class NeedAd(val quota: Quota?) : JobPhase
    data class Failed(val message: String) : JobPhase
}

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val appCtx = app as DownloaderApp
    private val prefs = appCtx.prefs

    val themeMode: StateFlow<Int> = prefs.themeMode

    private val _analyze = MutableStateFlow<AnalyzeState>(AnalyzeState.Idle)
    val analyze: StateFlow<AnalyzeState> = _analyze

    private val _job = MutableStateFlow<JobPhase>(JobPhase.None)
    val job: StateFlow<JobPhase> = _job

    private val _quota = MutableStateFlow<Quota?>(null)
    val quota: StateFlow<Quota?> = _quota

    private val _snack = MutableStateFlow<String?>(null)
    val snack: StateFlow<String?> = _snack

    /** الرابط المستخرج من نص ملصوق — تُحدّثه الواجهة في حقل الإدخال ثم تستهلكه */
    private val _cleanedUrl = MutableStateFlow<String?>(null)
    val cleanedUrl: StateFlow<String?> = _cleanedUrl

    private val _selectedFormat = MutableStateFlow<VideoFormat?>(null)
    val selectedFormat: StateFlow<VideoFormat?> = _selectedFormat

    private val historyDao by lazy { HistoryDb.get(getApplication()).dao() }
    val history: Flow<List<HistoryItem>> = historyDao.observeAll()

    private var repo: DownloaderRepository? = null
    private var lastAnalyzedUrl: String? = null
    private var pendingRequest: DownloadRequest? = null
    private var currentJobId: String? = null
    private var pollJobHandle: Job? = null

    init {
        refreshQuota()
    }

    private fun repository(): DownloaderRepository {
        repo?.let { return it }
        val fresh = DownloaderRepository(getApplication(), prefs.deviceId) { prefs.baseUrl }
        repo = fresh
        return fresh
    }

    // ═══════════ الحصة ═══════════

    fun refreshQuota() {
        viewModelScope.launch {
            runCatching { repository().quota() }
                .onSuccess { _quota.value = it }
                .onFailure { /* تُعرض حالة الحصة عند أول محاولة تحميل */ }
        }
    }

    // ═══════════ التحليل ═══════════

    /**
     * يقبل أي نص ملصوق (زر نسخ الرابط يضيف نصاً محيطاً غالباً) —
     * ننتزع أول رابط http(s) من النص ونعرضه في الحقل تلقائياً.
     */
    fun analyze(rawInput: String) {
        val clean = extractUrl(rawInput)
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            _analyze.value = AnalyzeState.Failed(
                "لم أعثر على رابط صالح — الصق رابطاً يبدأ بـ http أو https (زر النسخ يكفي حتى لو نُسخ مع نص محيط)"
            )
            return
        }
        if (_job.value !is JobPhase.None) {
            _snack.value = "هناك تحميل جارٍ — انتظر انتهاءه أو ألغِه"
            return
        }
        // مزامنة الحقل مع الرابط المنظّف (يحذف النص المحيط والمحارف الخفية)
        _cleanedUrl.value = clean
        _analyze.value = AnalyzeState.Loading(clean)
        viewModelScope.launch {
            try {
                val resp = repository().analyze(clean)
                val info = resp.video
                if (!resp.ok || info == null) {
                    _analyze.value = AnalyzeState.Failed(resp.error ?: "تعذر تحليل الرابط")
                } else {
                    lastAnalyzedUrl = clean
                    // اختيار تلقائي لأعلى جودة فيديو (أو أول صيغة صوت) —
                    // يوفر خطوة «اختر جودة أولاً» ويجعل الزر جاهزاً فوراً
                    _selectedFormat.value =
                        info.formats.firstOrNull { it.kind == "video" }
                            ?: info.formats.firstOrNull()
                    _analyze.value =
                        AnalyzeState.Ready(info, resp.demo, resp.demoReason, resp.cached)
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                _analyze.value = AnalyzeState.Failed(e.message ?: "تعذر الاتصال بالخادم")
            }
        }
    }

    fun selectFormat(format: VideoFormat) {
        _selectedFormat.value = format
    }

    // ═══════════ بدء التحميل ═══════════

    fun startDownload() {
        val state = _analyze.value as? AnalyzeState.Ready ?: return
        val format = _selectedFormat.value
        if (format == null) {
            _snack.value = "اختر جودة أولاً"
            return
        }
        val request = DownloadRequest(
            url = lastAnalyzedUrl ?: "",
            kind = format.kind,
            height = format.height,
            abr = format.abr,
            title = state.info.title,
            formatLabel = format.label,
            demo = if (state.demo) true else null,
            deviceId = prefs.deviceId
        )
        launchDownload(request)
    }

    private fun busy(): Boolean = _job.value is JobPhase.Queued ||
        _job.value is JobPhase.Downloading ||
        _job.value is JobPhase.Saving

    private fun launchDownload(request: DownloadRequest) {
        if (busy()) return
        _job.value = JobPhase.Queued(0)
        viewModelScope.launch {
            when (val result = repository().startDownload(request)) {
                is DownloaderRepository.StartResult.Started -> {
                    pendingRequest = null
                    followJob(result.jobId)
                }

                is DownloaderRepository.StartResult.NeedAd -> {
                    result.quota?.let { _quota.value = it }
                    pendingRequest = request
                    _job.value = JobPhase.NeedAd(result.quota)
                }

                is DownloaderRepository.StartResult.Failed -> {
                    _job.value = JobPhase.None
                    _snack.value = result.message
                    refreshQuota()
                }
            }
        }
    }

    // ═══════════ متابعة المهمة على الخادم ═══════════

    private fun followJob(jobId: String) {
        currentJobId = jobId
        pollJobHandle?.cancel()
        pollJobHandle = viewModelScope.launch {
            try {
                val finalJob = repository().pollJob(jobId) { state ->
                    _job.value = when (state.status) {
                        "queued" -> JobPhase.Queued(state.position ?: 0)
                        else -> JobPhase.Downloading(
                            state.progress, state.speedText, state.etaText
                        )
                    }
                }
                saveToDownloads(finalJob, jobId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _job.value = JobPhase.Failed(e.message ?: "فشل التحميل")
                currentJobId = null
                refreshQuota()
            }
        }
    }

    // ═══════════ حفظ الملف النهائي على الجهاز ═══════════
    //
    // استراتيجية ثلاثية ضد «فشل حفظ الملف»:
    //   1) DownloadManager (إشعارات النظام + استكمال تلقائي)
    //   2) إعادة إدراج جديدة حتى 3 محاولات (الخادم الآن لا يحذف الملف بعد أول تسليم)
    //   3) حفظ بديل يدوي مباشر (HttpURLConnection + MediaStore)

    private fun saveToDownloads(job: JobState, jobId: String) {
        val repository = repository()
        viewModelScope.launch {
            // تسجيل في السجل كـ «جاري الحفظ» ثم تحديث النتيجة
            val rowId = historyDao.insert(
                HistoryItem(
                    sourceUrl = lastAnalyzedUrl ?: "",
                    title = job.title ?: "تحميل",
                    thumbnail = null,
                    formatLabel = job.formatLabel ?: "",
                    fileName = job.fileName,
                    fileUri = null,
                    sizeBytes = job.sizeBytes,
                    status = "saving",
                    createdAt = System.currentTimeMillis()
                )
            )
            _job.value = JobPhase.Saving(0)
            val name = job.fileName ?: job.title
            val kind = job.kind ?: "video"
            var lastReason = ""

            // 1+2: DownloadManager حتى 3 إدراجات جديدة
            for (attempt in 1..3) {
                val handle = try {
                    repository.enqueueSave(jobId, kind, name, attempt)
                } catch (e: Exception) {
                    lastReason = "تعذر بدء الحفظ: ${e.message}"
                    break
                }
                var succeeded: String? = null
                repository.observeSave(handle.dmId).collect { progress ->
                    when (progress.status) {
                        DownloadManager.STATUS_SUCCESSFUL -> succeeded = progress.localUri ?: "dm://"
                        DownloadManager.STATUS_FAILED ->
                            lastReason = repository.dmReasonText(progress.reason)
                        else -> _job.value = JobPhase.Saving(progress.percent)
                    }
                }
                if (succeeded != null) {
                    _job.value = JobPhase.Done(handle.fileName, succeeded)
                    historyDao.updateResult(rowId, "completed", succeeded, job.sizeBytes)
                    currentJobId = null
                    refreshQuota()
                    return@launch
                }
                if (attempt < 3) delay(2500)
            }

            // 3: حفظ بديل يدوي — يفشل فقط إذا الخادم أو التخزين معطّل فعلاً
            _snack.value = "جاري الحفظ بطريقة بديلة…"
            repository.manualSave(jobId, kind, name) { pct ->
                _job.value = JobPhase.Saving(pct)
            }.onSuccess { uri ->
                _job.value = JobPhase.Done(name, uri)
                historyDao.updateResult(rowId, "completed", uri, job.sizeBytes)
                currentJobId = null
                refreshQuota()
            }.onFailure { e ->
                val msg = e.message
                _job.value = JobPhase.Failed(
                    if (msg?.contains("أعد التحليل") == true || msg?.contains("انتهت") == true) msg
                    else listOf(lastReason, msg).filter { s -> !s.isNullOrBlank() }
                        .joinToString(" — ").ifBlank { "فشل حفظ الملف — أعد المحاولة" }
                )
                historyDao.updateStatus(rowId, "failed")
                currentJobId = null
            }
        }
    }

    // ═══════════ الإعلان ← المكافأة ← إعادة المحاولة ═══════════

    fun dismissAd() {
        pendingRequest = null
        _job.value = JobPhase.None
    }

    /** إخفاء بطاقة النتيجة (نجاح أو فشل) */
    fun dismissJob() {
        if (_job.value is JobPhase.Failed || _job.value is JobPhase.Done) {
            _job.value = JobPhase.None
        }
    }

    /**
     * إعادة تهيئة الواجهة بعد تحميل ناجح — يحصل المستخدم على حقل رابط جديد
     * فارغاً، وأي تحميل تالٍ يمر مجدداً عبر فحص الحصة ← نافذة الإعلان.
     */
    fun resetForNewDownload() {
        lastAnalyzedUrl = null
        pendingRequest = null
        _selectedFormat.value = null
        _analyze.value = AnalyzeState.Idle
    }

    /** يُستدعى بعد إتمام مشاهدة الإعلان (AdMob أو العدّاد الاحتياطي) */
    fun onAdCompleted(fromAdMob: Boolean = false) {
        if (!fromAdMob) {
            appCtx.adManager.markFallbackShown()
        }
        viewModelScope.launch {
            val resp = repository().claimAdReward()
            if (resp.ok) {
                resp.quota?.let { _quota.value = it }
                _snack.value = "تمت إضافة محاولة جديدة — جاري بدء التحميل"
                val request = pendingRequest
                pendingRequest = null
                _job.value = JobPhase.None
                if (request != null) launchDownload(request)
            } else {
                pendingRequest = null
                _job.value = JobPhase.None
                _snack.value = resp.error ?: "تعذر منح المكافأة — أعد المحاولة"
                refreshQuota()
            }
        }
    }

    // ═══════════ الإلغاء والسجل ═══════════

    fun cancelJob() {
        val id = currentJobId ?: return
        pollJobHandle?.cancel()
        pollJobHandle = null
        viewModelScope.launch { repository().cancelJob(id) }
        _job.value = JobPhase.None
        currentJobId = null
        _snack.value = "أُلغيت المهمة"
    }

    fun deleteHistory(item: HistoryItem) {
        viewModelScope.launch { historyDao.delete(item) }
    }

    fun clearHistory() {
        viewModelScope.launch { historyDao.clearAll() }
    }

    fun consumeSnack() {
        _snack.value = null
    }

    fun consumeCleanedUrl() {
        _cleanedUrl.value = null
    }

    // ═══════════ الإعدادات (للمالك فقط) ═══════════

    fun setThemeMode(mode: Int) = prefs.setThemeMode(mode)

    /** التحقق من رمز المالك — يفتح بوابة الإعدادات المخفية */
    fun validateOwnerPin(pin: String): Boolean = pin.trim() == prefs.ownerPin

    /** تغيير رمز المالك من داخل الإعدادات */
    fun setOwnerPin(pin: String) {
        val clean = pin.trim()
        if (clean.length >= 4) prefs.ownerPin = clean
    }

    /** تحديث عنوان الخادم — يعيد true عند صلاحية الرابط */
    fun updateBaseUrl(url: String): Boolean {
        val clean = url.trim().trimEnd('/')
        if (!clean.startsWith("https://") && !clean.startsWith("http://")) return false
        prefs.baseUrl = clean
        repo = null   // إعادة بناء العميل بعنوان جديد
        return true
    }

    fun currentBaseUrl(): String = prefs.baseUrl

    fun adsWatchedToday(): Int = appCtx.adManager.adsWatchedToday()

    /** تحويل مسارات المصغرات النسبية (وضع المعاينة) إلى مطلقة */
    fun absoluteUrl(url: String?): String? {
        if (url == null) return null
        if (url.startsWith("http")) return url
        return prefs.baseUrl.trimEnd('/') + url
    }

    val adDurationSec: Int get() = com.videodownloader.app.ads.AdManager.AD_DURATION_SEC

    // ═══ كود الإعلان الحقيقي — يضبطه المالك من الإعدادات المخفية ═══

    fun currentAdCode(): String = prefs.adCodeHtml

    fun setAdCode(code: String) {
        prefs.adCodeHtml = code
    }
}
