package com.videodownloader.app

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.google.android.gms.ads.MobileAds
import com.videodownloader.app.ads.AdManager
import com.videodownloader.app.data.prefs.AppPrefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

// ═══════════════════════════════════════════════════════
// فئة التطبيق — تهيئة التفضيلات والإعلانات مرة واحدة
//
// ‹keep-alive داخلي›:
//   خادم Render المجاني يسكت بعد ~15 دقيقة خمول، وأول ضغطة بعده
//   تنتظر 30-60 ثانية (بداية باردة). أثناء فتح التطبيق نرسل ping
//   كل 4 دقائق إلى /api/health فيبقى الخادم مستيقظاً ويرد فوراً
//   عند أي ضغطة زر. يبدأ مع أول شاشة ويتوقف عند إغلاق التطبيق.
// ═══════════════════════════════════════════════════════

class DownloaderApp : Application() {

    lateinit var prefs: AppPrefs
        private set
    lateinit var adManager: AdManager
        private set

    companion object {
        /** فاصل ping الخادم — أقل من مهلة سبات Render (~15 دقيقة) */
        const val KEEP_ALIVE_INTERVAL_SEC = 240L
    }

    private val keepAliveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var keepAliveJob: Job? = null
    private val resumedCount = AtomicInteger(0)

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        adManager = AdManager(this)
        MobileAds.initialize(this) { }
        adManager.preload()

        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) {
                if (resumedCount.incrementAndGet() == 1) startKeepAlive()
            }

            override fun onActivityStopped(activity: Activity) {
                if (resumedCount.decrementAndGet() <= 0) stopKeepAlive()
            }

            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    // ═══ keep-alive: ping دوري للخادم أثناء فتح التطبيق ═══

    private fun startKeepAlive() {
        keepAliveJob?.cancel()
        keepAliveJob = keepAliveScope.launch {
            while (isActive) {
                pingHealth()
                delay(KEEP_ALIVE_INTERVAL_SEC * 1000)
            }
        }
    }

    private fun stopKeepAlive() {
        keepAliveJob?.let { keepAliveScope.launch { it.cancelAndJoin() } }
        keepAliveJob = null
    }

    /** ping خفيف — GET /api/health بتجاهل كامل للنتيجة والأخطاء */
    private fun pingHealth() {
        try {
            val base = prefs.baseUrl.trimEnd('/')
            val conn = URL("$base/api/health").openConnection() as HttpURLConnection
            conn.connectTimeout = 10_000
            conn.readTimeout = 10_000
            conn.requestMethod = "GET"
            conn.responseCode
            conn.disconnect()
        } catch (_: Exception) {
            // الخادم غير متاح الآن — سيُعاد ping في الدورة التالية
        }
    }
}
