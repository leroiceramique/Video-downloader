package com.videodownloader.app.ads

import android.app.Activity
import android.content.Context
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.videodownloader.app.BuildConfig

// ═══════════════════════════════════════════════════════════════
// مدير الإعلانات — «شاهد إعلاناً ← احصل على محاولة»
//
// التحقق من المكافأة آمن خادمياً عبر AdMob SSV:
//   قبل كل عرض تُضبط ServerSideVerificationOptions بمعرّف الجهاز،
//   وبعد الإتمام تستدعي خوادم Google نقطة /api/admob/ssv على الخادم
//   وتتحقق من التوقيع الرقمي ثم تمنح المحاولة — العميل لا يمنح
//   نفسه شيئاً إطلاقاً.
//
// الحد اليومي والفاصل الزمني يقاسان على الخادم (UTC) حصراً —
// العدادات المحلية أُزيلت نهائياً (لا SharedPreferences ولا ساعة جهاز):
//   واجهة المستخدم تقرأ adsWatchedToday و secondsUntilNextAd من /api/quota.
//
// حماية سياسات الإعلانات والبطارية:
//   backoff أسّي عند فشل preload (30 ث → 10 دقائق) يمنع عاصفة الطلبات،
//   وعرض واحد فقط في نفس اللحظة، ولا reload مكرر أثناء العرض.
// ═══════════════════════════════════════════════════════════════

class AdManager(
    context: Context,
    private val deviceIdProvider: () -> String
) {

    companion object {
        // مرجع عرض فقط — الحقيقة المعتمدة قيم الخادم في /api/quota
        const val MIN_INTERVAL_SEC = 20
        const val DAILY_CAP = 20

        // backoff أسّي عند فشل التحميل — ثوانٍ قبل المحاولة التالية
        private val BACKOFF_STEPS_SEC = longArrayOf(30, 60, 120, 300, 600)
    }

    private val appContext = context.applicationContext

    private var rewarded: RewardedAd? = null
    private var loading = false
    private var showing = false
    private var failCount = 0
    private var lastFailAt = 0L

    /**
     * تحميل الإعلان مسبقاً — يُستدعى عند الإقلاع وبعد كل مشاهدة.
     * مع backoff أسّي عند الفشل المتكرر (حماية البطارية ومنع حظر الطلبات).
     */
    fun preload() {
        if (loading || rewarded != null || showing) return
        if (failCount > 0) {
            val step = BACKOFF_STEPS_SEC[
                (failCount - 1).coerceAtMost(BACKOFF_STEPS_SEC.lastIndex)
            ]
            val elapsedSec = (System.currentTimeMillis() - lastFailAt) / 1000
            if (elapsedSec < step) return
        }
        loading = true
        RewardedAd.load(
            appContext,
            BuildConfig.ADMOB_REWARDED_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewarded = ad
                    loading = false
                    failCount = 0
                    // ضبط SSV فور التحميل — يُعاد ضبطها قبل العرض أيضاً احتياطاً
                    ad.serverSideVerificationOptions = buildSsvOptions()
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewarded = null
                    loading = false
                    failCount += 1
                    lastFailAt = System.currentTimeMillis()
                }
            }
        )
    }

    val isReady: Boolean
        get() = rewarded != null

    /** خيارات SSV — user_id = معرّف الجهاز يصل الخادم مع استدعاء Google */
    private fun buildSsvOptions(): ServerSideVerificationOptions =
        ServerSideVerificationOptions.Builder()
            .setUserId(deviceIdProvider())
            .build()

    /**
     * عرض الإعلان المكافئ الجاهز.
     * يعيد false إن لم يوجد إعلان محمّل أو كان عرض آخر جارياً —
     * عندها تعرض الواجهة البديل من الخادم أو رسالة عدم التوفر.
     *
     * onEarned تُستدعى فقط عند الإتمام الفعلي (onUserEarnedReward) —
     * عندها تسجّل Google المكافأة خادمياً عبر SSV دون أي تصرف من العميل.
     */
    fun tryShow(
        activity: Activity,
        onEarned: () -> Unit,
        onDismissed: () -> Unit
    ): Boolean {
        val ad = rewarded ?: return false
        if (showing) return false

        showing = true
        ad.serverSideVerificationOptions = buildSsvOptions()
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                showing = false
                rewarded = null
                preload()
                onDismissed()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                showing = false
                rewarded = null
                preload()
                onDismissed()
            }
        }
        ad.show(activity) { _ ->
            onEarned()
        }
        return true
    }
}
