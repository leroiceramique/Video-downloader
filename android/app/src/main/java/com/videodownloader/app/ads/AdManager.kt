package com.videodownloader.app.ads

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.videodownloader.app.BuildConfig
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ═══════════════════════════════════════════════════════════════
// مدير الإعلانات — «شاهد إعلاناً ← احصل على محاولة»
//
// المسار الأساسي: إعلان AdMob مكافئ (يُحمّل مسبقاً)
// المسار الاحتياطي: عدّاد 15 ثانية داخل التطبيق (نفس سلوك الويب)
//   — نقطة الربط لشبكات Adsterra / PropellerAds عبر WebView
//
// الحماية مطابقة لمنطق الخادم:
//   فاصل ≥ 20 ثانية بين مكافأتين + سقف 20 إعلاناً يومياً
// ═══════════════════════════════════════════════════════════════

class AdManager(context: Context) {

    companion object {
        const val AD_DURATION_SEC = 15
        const val MIN_INTERVAL_SEC = 20
        const val DAILY_CAP = 20

        private const val PREFS = "vd_ads"
        private const val KEY_LAST = "last_ad_at"
        private const val KEY_DATE = "ad_date"
        private const val KEY_COUNT = "ad_count"
    }

    private val appContext = context.applicationContext
    private val sp = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private var rewarded: RewardedAd? = null
    private var loading = false

    /** تحميل الإعلان مسبقاً — يُستدعى عند الإقلاع وبعد كل مشاهدة */
    fun preload() {
        if (loading || rewarded != null) return
        loading = true
        RewardedAd.load(
            appContext,
            BuildConfig.ADMOB_REWARDED_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewarded = ad
                    loading = false
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewarded = null
                    loading = false
                }
            }
        )
    }

    val isReady: Boolean
        get() = rewarded != null

    /** فحص الحماية قبل العرض — نسخة محلية من قواعد الخادم */
    fun canShowNow(): Boolean {
        val today = utcToday()
        if (sp.getString(KEY_DATE, null) != today) return true   // يوم جديد
        if (sp.getInt(KEY_COUNT, 0) >= DAILY_CAP) return false
        val elapsedSec = (System.currentTimeMillis() - sp.getLong(KEY_LAST, 0)) / 1000
        if (elapsedSec < MIN_INTERVAL_SEC) return false
        return true
    }

    /** الثواني المتبقية حتى يُسمح بإعلان جديد */
    fun secondsUntilNextAd(): Int {
        val elapsedSec = (System.currentTimeMillis() - sp.getLong(KEY_LAST, 0)) / 1000
        val remain = MIN_INTERVAL_SEC - elapsedSec
        return if (remain > 0) remain.toInt() else 0
    }

    fun adsWatchedToday(): Int =
        if (sp.getString(KEY_DATE, null) == utcToday()) sp.getInt(KEY_COUNT, 0) else 0

    /**
     * عرض الإعلان المكافئ الجاهز.
     * يعيد false إن لم يوجد إعلان محمّل أو خرق الحماية —
     * عندها تعرض الواجهة العدّاد التجريبي (15 ثانية) بديلاً عنه.
     */
    fun tryShow(
        activity: Activity,
        onEarned: () -> Unit,
        onDismissed: () -> Unit
    ): Boolean {
        val ad = rewarded ?: return false
        if (!canShowNow()) return false

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                rewarded = null
                preload()
                onDismissed()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                rewarded = null
                preload()
                onDismissed()
            }
        }
        ad.show(activity) { _ ->
            markShown()
            onEarned()
        }
        return true
    }

    /** تسجيل إتمام العدّاد التجريبي (المسار الاحتياطي) */
    fun markFallbackShown() = markShown()

    // ═══════════ أدوات خاصة ═══════════

    private fun markShown() {
        val today = utcToday()
        val count =
            if (sp.getString(KEY_DATE, null) == today) sp.getInt(KEY_COUNT, 0) + 1 else 1
        sp.edit()
            .putString(KEY_DATE, today)
            .putInt(KEY_COUNT, count)
            .putLong(KEY_LAST, System.currentTimeMillis())
            .apply()
    }

    private fun utcToday(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
}
