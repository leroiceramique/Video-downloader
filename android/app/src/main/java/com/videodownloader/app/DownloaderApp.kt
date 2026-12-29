package com.videodownloader.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.videodownloader.app.ads.AdManager
import com.videodownloader.app.data.prefs.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL

// ═══════════════════════════════════════════════════════════════
// فئة التطبيق — تهيئة التفضيلات والإعلانات مرة واحدة
// + إبقاء الخادم مستيقظاً ما دام التطبيق في المقدمة:
// خادم Render المجاني يتعطل بعد 15 دقيقة خمول فأول تحميل يصبح
// بطيئاً جداً (~50 ثانية إقلاع بارد) — ping كل 4 دقائق يمنع ذلك
//
// الإعلانات: لا تُهيّأ أي مكتبة إعلانات هنا — MainViewModel يسحب
// إعداد المزوّد من الخادم (GET /api/ads/config → provider +
// startioAppId) ويستدعي adManager.applyServerConfig فيفعّل
// Start.io أو AdMob أو الويب أو يوقف الجميع حسب قرار الخادم.
// ═══════════════════════════════════════════════════════════════

class DownloaderApp : Application() {

    lateinit var prefs: AppPrefs
        private set
    lateinit var adManager: AdManager
        private set

    private var startedActivities = 0
    private var keepAliveJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        // معرّف الجهاز يُمرّر إلى AdManager ليصبح user_id في AdMob SSV —
        // بهذا تُنسب المكافأة الخادمية للجهاز الذي شاهد الإعلان فعلاً
        adManager = AdManager(this) { prefs.deviceId }
        registerActivityLifecycleCallbacks(KeepAliveLifecycle())
    }

    private inner class KeepAliveLifecycle : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            startedActivities++
            if (startedActivities == 1) startKeepAlive()
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities = (startedActivities - 1).coerceAtLeast(0)
            if (startedActivities == 0) stopKeepAlive()
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
        override fun onActivityResumed(activity: Activity) {}
        override fun onActivityPaused(activity: Activity) {}
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
        override fun onActivityDestroyed(activity: Activity) {}
    }

    /** ping فوري ثم كل 4 دقائق — أقصر من مهلة خمول Render (15 دقيقة) */
    private fun startKeepAlive() {
        if (keepAliveJob?.isActive == true) return
        keepAliveJob = CoroutineScope(Dispatchers.IO).launch {
            while (isActive) {
                pingHealth()
                delay(4 * 60 * 1000L)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = null
    }

    private suspend fun pingHealth() {
        try {
            val conn = URL(prefs.baseUrl.trimEnd('/') + "/api/health")
                .openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 20_000
            try {
                conn.responseCode
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            // الخادم غير متاح الآن — المحاولة القادمة بعد 4 دقائق
        }
    }
}
