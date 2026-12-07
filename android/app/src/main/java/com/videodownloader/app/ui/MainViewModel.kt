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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

// ═══════════════════════════════════════════════════════════════
// ViewModel الرئيسي — آلة الحالات الكاملة لدورة التحميل:
//
//   تحليل ← اختيار جودة ← بدء تحميل
//     ├─ 200: متابعة المهمة ← حفظ في مجلد التنزيلات ← سجل
//     ├─ 402 needAd: إعلان ← مكافأة ← إعادة المحاولة تلقائياً
//     └─ خطأ: رسالة عربية + تحديث الحصة
// ═══════════════════════════════════════════════════════════════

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

    private val _selectedFormat = MutableStateFlow<VideoFormat?>(null)
    val selectedFormat: StateFlow<VideoFormat?> = _selectedFormat

    private val historyDao by lazy { HistoryDb.get(getApplication()).dao() }
    val history: Flow<List<HistoryItem>> = historyDao.observeAll()

    private var repo: DownloaderRepository? = null
    private var selectedFormat: VideoFormat? = null
    private var lastAnalyzedUrl: String? = null
    private var pendingRequest: DownloadRequest? = null
    private var currentJobId: String? = null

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

    fun analyze(url: String) {
        val clean = url.trim()
        if (!clean.startsWith("http://") && !clean.startsWith("https://")) {
            _analyze.value = AnalyzeState.Failed("أدخل رابطاً صحيحاً يبدأ بـ http أو https")
            return
        }
        if (_job.value !is JobPhase.None) {
            _snack.value = "هناك تحميل جارٍ — انتظر انتهاءه أو ألغِه"
            return
        }
        _analyze.value = AnalyzeState.Loading(clean)
        viewModelScope.launch {
            try {
                val resp = repository().analyze(clean)
                val info = resp.video
                if (!resp.ok || info == null) {
                    _analyze.value = AnalyzeState.Failed(resp.error ?: "تعذر تحليل الرابط")
                } else {
                    lastAnalyzedUrl = clean
                    _selectedFormat.value = null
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
        viewModelScope.launch {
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

            val handle = try {
                repository.enqueueSave(jobId, job.kind ?: "video", job.fileName ?: job.title)
            } catch (e: Exception) {
                _job.value = JobPhase.Failed("تعذر بدء الحفظ: ${e.message}")
                historyDao.updateStatus(rowId, "failed")
                currentJobId = null
                return@launch
            }

            repository.observeSave(handle.dmId).collect { progress ->
                when (progress.status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        _job.value = JobPhase.Done(handle.fileName, progress.localUri)
                        historyDao.updateResult(
                            rowId, "completed", progress.localUri, job.sizeBytes
                        )
                        currentJobId = null
                        refreshQuota()
                    }

                    DownloadManager.STATUS_FAILED -> {
                        _job.value = JobPhase.Failed("فشل حفظ الملف على الجهاز — أعد المحاولة")
                        historyDao.updateStatus(rowId, "failed")
                        currentJobId = null
                    }

                    else -> _job.value = JobPhase.Saving(progress.percent)
                }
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

    /** يُستدعى بعد إتمام مشاهدة الإعلان (AdMob أو العدّاد الاحتياطي) */
    fun onAdCompleted() {
        appCtx.adManager.markFallbackShown()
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

    // ═══════════ الإعدادات ═══════════

    fun setThemeMode(mode: Int) = prefs.setThemeMode(mode)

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
}
