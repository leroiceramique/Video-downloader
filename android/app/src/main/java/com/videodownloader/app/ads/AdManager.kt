package com.videodownloader.app.ads

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.startapp.sdk.adsbase.Ad
import com.startapp.sdk.adsbase.StartAppAd
import com.startapp.sdk.adsbase.StartAppSDK
import com.startapp.sdk.adsbase.adlisteners.AdDisplayListener
import com.startapp.sdk.adsbase.adlisteners.AdEventListener
import com.startapp.sdk.adsbase.adlisteners.VideoListener
import com.videodownloader.app.BuildConfig

// ═══════════════════════════════════════════════════════════════
// مدير الإعلانات — واجهة واحدة فوق مزوّدين يحددهم الخادم حصراً
// (GET /api/ads/config → provider) ويتغيّر دون إعادة نشر:
//
//   startio   → Start.io SDK: فيديو مكافئ (أو Interstitial بديل عند
//               عدم توفر الفيديو) — تهيئة بمعرّف التطبيق من الخادم
//   webview   → إعلان ويب (Adsterra/Monetag) داخل نافذة العدّاد —
//               الكود والمدة من جلسة الخادم (AdCountdownDialog)
//   admob     → AdMob المكافئ + SSV — جاهز عند النشر على متجر رسمي؛
//               خوادم Google تتحقق من التوقيع وتمنح خادمياً
//   disabled  → لا إعلانات نهائياً — الواجهة تعرض رسالة عدم التوفر
//
// المكافأة لا تُمنح من العميل أبداً: مسار Start.io/الويب يتطلب جلسة
// بساعة الخادم + زمن مكتمل، ومسار AdMob يمنح عبر SSV خادمياً.
// الحد اليومي والفاصل الزمني يقاسان على الخادم (UTC) حصراً —
// الواجهة تقرأ adsWatchedToday و secondsUntilNextAd من /api/quota.
// ═══════════════════════════════════════════════════════════════

class AdManager(
    context: Context,
    private val deviceIdProvider: () -> String
) {

    companion object {
        // للعرض في الإعدادات فقط — الحقيقة المعتمدة قيم الخادم في /api/quota
        const val MIN_INTERVAL_SEC = 20
        const val DAILY_CAP = 20

        // backoff أسّي عند فشل التحميل — ثوانٍ قبل المحاولة التالية
        val BACKOFF_STEPS_SEC = longArrayOf(30, 60, 120, 300, 600)
    }

    private val appContext = context.applicationContext

    @Volatile
    var activeProvider: String = "disabled"
        private set

    private var startio: StartioAdsProvider? = null
    private var admob: AdmobAdsProvider? = null

    /**
     * تطبيق إعداد المزوّد القادم من الخادم — يُستدعى عند الإقلاع وعند
     * كل تحديث للإعداد. مزوّد غير معروف = disabled (أمان افتراضي).
     * لا تُهيّأ SDK إلا عند اختيار مزوّدها فعلاً — بلا استهلاك بطارية
     * أو شبكة لمزوّد غير مُفعّل.
     */
    fun applyServerConfig(provider: String?, startioAppId: String?) {
        val kind = when (provider?.trim()?.lowercase()) {
            "startio", "webview", "admob" -> provider.trim().lowercase()
            else -> "disabled"
        }
        activeProvider = kind
        when (kind) {
            "startio" -> {
                val p = startio ?: StartioAdsProvider(appContext).also { startio = it }
                p.ensureInit(startioAppId)
                p.preload()
            }

            "admob" -> {
                val p = admob ?: AdmobAdsProvider(appContext, deviceIdProvider).also { admob = it }
                p.preload()
            }

            else -> {
                // webview لا يحتاج تحميلاً مسبقاً (نافذة العدّاد تديره)،
                // وdisabled يوقف كل شيء — تُفرغ الإعلانات الجاهزة
                startio?.release()
                admob?.release()
            }
        }
    }

    val isReady: Boolean
        get() = when (activeProvider) {
            "startio" -> startio?.isReady == true
            "admob" -> admob?.isReady == true
            else -> false
        }

    fun preload() {
        when (activeProvider) {
            "startio" -> startio?.preload()
            "admob" -> admob?.preload()
        }
    }

    /** آخر سبب فشل تحميل من مزوّد الإعلانات — يظهر للمستخدم كتلميح تشخيصي */
    val lastLoadError: String?
        get() = when (activeProvider) {
            "startio" -> startio?.lastError
            "admob" -> admob?.lastError
            else -> null
        }

    /**
     * محاولة تحميل فورية بمبادرة المستخدم (زر «مشاهدة إعلان») — تتجاوز
     * بوابة التراجع الخلفية مرة واحدة، وتردّ بالنتيجة عند اكتمال التحميل
     * (نجاح = إعلان جاهز للعرض، فشل = السبب مُسجّل في lastLoadError).
     * الإجابة من الخيط الرئيسي عبر استدعاءات مزوّدي الإعلانات.
     */
    fun forcePreload(onDone: (Boolean) -> Unit) {
        when (activeProvider) {
            "startio" -> startio?.forcePreload(onDone) ?: onDone(false)
            "admob" -> admob?.forcePreload(onDone) ?: onDone(false)
            else -> onDone(false)
        }
    }

    /**
     * عرض الإعلان حسب المزوّد النشط. يعيد false إن لم يوجد إعلان جاهز
     * أو كان مزوّد العرض نافذة ويب — عندها تعرض الواجهة البديل من
     * الخادم أو رسالة «تعذّر تحميل الإعلان حالياً».
     */
    fun tryShow(
        activity: Activity,
        onEarned: () -> Unit,
        onDismissed: () -> Unit
    ): Boolean = when (activeProvider) {
        "startio" -> startio?.tryShow(activity, onEarned, onDismissed) ?: false
        "admob" -> admob?.tryShow(activity, onEarned, onDismissed) ?: false
        else -> false
    }
}

// ═══════════════════════════════════════════════════════════════
// مزوّد Start.io — فيديو مكافئ مع Interstitial كبديل عند عدم التوفر
//
// حماية سياسات الإعلانات والبطارية: preload واحد جاهز دائماً،
// backoff أسّي عند الفشل (30 ث ← 10 دقائق)، عرض واحد في نفس اللحظة.
// ═══════════════════════════════════════════════════════════════

class StartioAdsProvider(private val appContext: Context) {

    private val main = Handler(Looper.getMainLooper())

    private var initialized = false
    private var ad: StartAppAd? = null
    private var isRewarded = true
    private var loading = false
    private var failCount = 0
    private var lastFailAt = 0L

    /** آخر سبب فشل تحميل — نص الشبكة الخام إن وُجد وإلا no-fill */
    @Volatile
    var lastError: String? = null
        private set

    /** استدعاء معلّق لـ forcePreload — يُطلق مرة واحدة عند اكتمال التحميل */
    private var pendingCb: ((Boolean) -> Unit)? = null

    private fun firePending(ok: Boolean) {
        val cb = pendingCb
        pendingCb = null
        cb?.invoke(ok)
    }

    /** تهيئة SDK مرة واحدة بمعرّف التطبيق القادم من الخادم */
    fun ensureInit(appId: String?) {
        if (initialized) return
        val id = appId?.trim().orEmpty()
        if (id.isEmpty()) return // لا معرّف من الخادم = لا تهيئة ولا إعلانات
        StartAppSDK.initParams(appContext, id)
            .setReturnAdsEnabled(false) // بلا إعلانات عودة — تقليل الإزعاج
            .init()
        if (BuildConfig.DEBUG) StartAppSDK.setTestAdsEnabled(true)
        initialized = true
    }

    fun release() {
        ad = null
        loading = false
        firePending(false)
    }

    /**
     * تحميل مسبق: فيديو مكافئ أولاً، وInterstitial عند فشله.
     * backoff أسّي يمنع عاصفة الطلبات عند الفشل المتكرر.
     */
    fun preload() {
        if (!initialized || loading || ad != null) return
        if (failCount > 0) {
            val step = AdManager.BACKOFF_STEPS_SEC[
                (failCount - 1).coerceAtMost(AdManager.BACKOFF_STEPS_SEC.lastIndex)
            ]
            val elapsedSec = (System.currentTimeMillis() - lastFailAt) / 1000
            if (elapsedSec < step) return
        }
        loading = true
        isRewarded = true
        loadRewarded()
    }

    private fun loadRewarded() {
        val candidate = StartAppAd(appContext)
        candidate.loadAd(
            StartAppAd.AdMode.REWARDED_VIDEO,
            object : AdEventListener {
                override fun onReceiveAd(a: Ad) {
                    loading = false
                    failCount = 0
                    lastError = null
                    ad = candidate
                    firePending(true)
                }

                override fun onFailedToReceiveAd(a: Ad?) {
                    // تسجيل سبب الشبكة الخام للتشخيص ثم بديل: Interstitial —
                    // المكافأة بعده تبقى معلقة بجلسة الخادم وزمنها
                    lastError = a?.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "no-fill (فيديو مكافئ)"
                    isRewarded = false
                    loadInterstitial()
                }
            }
        )
    }

    private fun loadInterstitial() {
        val candidate = StartAppAd(appContext)
        candidate.loadAd(
            object : AdEventListener {
                override fun onReceiveAd(a: Ad) {
                    loading = false
                    failCount = 0
                    lastError = null
                    ad = candidate
                    firePending(true)
                }

                override fun onFailedToReceiveAd(a: Ad?) {
                    loading = false
                    failCount += 1
                    lastFailAt = System.currentTimeMillis()
                    lastError = a?.errorMessage?.trim()?.takeIf { it.isNotEmpty() }
                        ?: "no-fill (Interstitial)"
                    scheduleRetry()
                    firePending(false)
                }
            }
        )
    }

    /**
     * تحميل فوري بمبادرة المستخدم — يتجاوز بوابة التراجع مرة واحدة لأنه
     * طلب صريح داخل نافذة الانتظار، لا عاصفة طلبات خلفية. إن كان تحميل
     * جارٍ بالفعل يُعلّق الاستدعاء ويردّ عند اكتماله.
     */
    fun forcePreload(onDone: (Boolean) -> Unit) {
        if (ad != null) {
            onDone(true)
            return
        }
        pendingCb = onDone
        if (loading) return
        loading = true
        isRewarded = true
        loadRewarded()
    }

    /** إعادة محاولة هادئة بعد آخر خطوة backoff — بلا استيقاظ الشبكة عبطاً */
    private fun scheduleRetry() {
        val step = AdManager.BACKOFF_STEPS_SEC[
            (failCount - 1).coerceAtMost(AdManager.BACKOFF_STEPS_SEC.lastIndex)
        ]
        main.postDelayed({ preload() }, step * 1000L)
    }

    val isReady: Boolean
        get() = ad != null

    /**
     * عرض الإعلان الجاهز.
     * onEarned: فيديو مكافئ → اكتملت المشاهدة (onVideoCompleted)
     *           Interstitial → بدأ العرض فعلاً (adDisplayed) — المنح
     *           يبقى معلقاً بجلسة الخادم وزمنها المكتمل بساعتها
     * onDismissed: أُغلق الإعلان قبل الإتمام أو لم يُعرض أصلاً
     */
    fun tryShow(
        activity: Activity,
        onEarned: () -> Unit,
        onDismissed: () -> Unit
    ): Boolean {
        val current = ad ?: return false
        ad = null // الإعلان يُستهلك بمرة واحدة
        var ended = false

        fun fireEarn() {
            if (!ended) {
                ended = true
                preload() // جهّز التالي فوراً
                onEarned()
            }
        }

        fun fireDismiss() {
            if (!ended) {
                ended = true
                preload()
                onDismissed()
            }
        }

        // مستمع العرض — متاح عبر showAd(listener) كما في التكاملات الرسمية
        val displayListener = object : AdDisplayListener {
            override fun adDisplayed(a: Ad?) {
                // Interstitial: لا مؤشر إتمام فيديو — بدء العرض الفعلي
                // هو إشارة الإنجاز، والتحقق الزمني يبقى على الخادم
                if (!isRewarded) fireEarn()
            }

            override fun adHidden(a: Ad?) {
                // أُغلق — في الفيديو المكافئ كان onVideoCompleted قد استُدعى
                fireDismiss()
            }

            override fun adClicked(a: Ad?) {}

            override fun adNotDisplayed(a: Ad?) {
                fireDismiss()
            }
        }

        if (isRewarded) {
            current.setVideoListener(VideoListener { fireEarn() })
        }

        // ربط سياق النشاط قبل العرض (نمط التكاملات الرسمية)
        current.context = activity
        val shown = current.showAd(displayListener)
        if (!shown) {
            fireDismiss()
            return false
        }
        return true
    }
}

// ═══════════════════════════════════════════════════════════════
// مزوّد AdMob — مكافأة تُتحقّق خادمياً عبر SSV (جاهز عند النشر)
// ═══════════════════════════════════════════════════════════════

class AdmobAdsProvider(
    private val appContext: Context,
    private val deviceIdProvider: () -> String
) {

    private var mobileAdsReady = false
    private var rewarded: RewardedAd? = null
    private var loading = false
    private var showing = false
    private var failCount = 0
    private var lastFailAt = 0L

    /** آخر سبب فشل تحميل — رسالة الشبكة الخام للتشخيص */
    @Volatile
    var lastError: String? = null
        private set

    /** استدعاء معلّق لـ forcePreload — يُطلق مرة واحدة عند اكتمال التحميل */
    private var pendingCb: ((Boolean) -> Unit)? = null

    private fun firePending(ok: Boolean) {
        val cb = pendingCb
        pendingCb = null
        cb?.invoke(ok)
    }

    fun release() {
        rewarded = null
        loading = false
        showing = false
        firePending(false)
    }

    fun preload() {
        if (loading || rewarded != null || showing) return
        if (failCount > 0) {
            val step = AdManager.BACKOFF_STEPS_SEC[
                (failCount - 1).coerceAtMost(AdManager.BACKOFF_STEPS_SEC.lastIndex)
            ]
            val elapsedSec = (System.currentTimeMillis() - lastFailAt) / 1000
            if (elapsedSec < step) return
        }
        if (!mobileAdsReady) {
            // تهيئة مؤجلة — لا تُهيّأ مكتبة AdMob إلا عند اختيار الخادم
            // لهذا المزوّد فعلاً (provider=admob)
            loading = true
            MobileAds.initialize(appContext) {
                mobileAdsReady = true
                loading = false
                preload()
            }
            return
        }
        loading = true
        startLoad()
    }

    /**
     * تحميل فوري بمبادرة المستخدم — يتجاوز بوابة التراجع مرة واحدة.
     * إن كانت تهيئة MobileAds جارية يُعلّق الاستدعاء ويردّ بعد اكتمالها.
     */
    fun forcePreload(onDone: (Boolean) -> Unit) {
        if (rewarded != null) {
            onDone(true)
            return
        }
        pendingCb = onDone
        if (loading || showing) return
        if (!mobileAdsReady) {
            loading = true
            MobileAds.initialize(appContext) {
                mobileAdsReady = true
                loading = false
                startLoad()
            }
            return
        }
        loading = true
        startLoad()
    }

    /** طلب تحميل المكافأة نفسه — يفترض loading=true وقد ضُبط بوابة التراجع */
    private fun startLoad() {
        RewardedAd.load(
            appContext,
            BuildConfig.ADMOB_REWARDED_ID,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(ad: RewardedAd) {
                    rewarded = ad
                    loading = false
                    failCount = 0
                    lastError = null
                    // ضبط SSV فور التحميل — يُعاد ضبطها قبل العرض احتياطاً
                    ad.setServerSideVerificationOptions(buildSsvOptions())
                    firePending(true)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    rewarded = null
                    loading = false
                    failCount += 1
                    lastFailAt = System.currentTimeMillis()
                    lastError = error.message?.takeIf { it.isNotBlank() } ?: "no-fill"
                    firePending(false)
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

    /** يعيد false إن لم يوجد إعلان محمّل أو كان عرض آخر جارياً */
    fun tryShow(
        activity: Activity,
        onEarned: () -> Unit,
        onDismissed: () -> Unit
    ): Boolean {
        val ad = rewarded ?: return false
        if (showing) return false

        showing = true
        ad.setServerSideVerificationOptions(buildSsvOptions())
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
