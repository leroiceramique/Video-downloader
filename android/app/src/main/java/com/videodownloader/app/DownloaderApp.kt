package com.videodownloader.app

import android.app.Application
import com.google.android.gms.ads.MobileAds
import com.videodownloader.app.ads.AdManager
import com.videodownloader.app.data.prefs.AppPrefs

// ═══════════════════════════════════════════════════════════════
// فئة التطبيق — تهيئة التفضيلات والإعلانات مرة واحدة
// ═══════════════════════════════════════════════════════════════

class DownloaderApp : Application() {

    lateinit var prefs: AppPrefs
        private set
    lateinit var adManager: AdManager
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        adManager = AdManager(this)
        MobileAds.initialize(this) { }
        adManager.preload()
    }
}
