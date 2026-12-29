// ═══════════════════════════════════════════════════════════════
// الإعدادات المركزية — كل الأرقام المهمة في مكان واحد
// عدّل هنا فقط، لا حاجة لتعديل بقية الكود
// ═══════════════════════════════════════════════════════════════

export const CONFIG = {
  // حد الحجم الأقصى للملف المحمّل (ميجابايت) — كما طلب المستخدم: 500
  MAX_FILE_SIZE_MB: 500,

  // نظام المحاولات: محاولة مجانية واحدة كل 24 ساعة لكل جهاز
  FREE_ATTEMPTS_PER_DAY: 1,
  ATTEMPT_RESET_HOURS: 24,

  // الإعلان التجريبي: مدة العداد بالثواني
  AD_DURATION_SEC: 15,
  // حماية من التلاعب: أقل فاصل زمني بين مكافأتين إعلانيتين لكل جهاز
  AD_MIN_INTERVAL_SEC: 20,
  // أقصى عدد مكافآت إعلانية يومياً لكل جهاز
  AD_DAILY_CAP: 20,

  // مقاومة الضغط: عدد التحميلات المتزامنة + حجم الطابور
  // ارفع MAX_CONCURRENT_DOWNLOADS على خادم قوي (كل مهمة = عملية yt-dlp)
  MAX_CONCURRENT_DOWNLOADS: 2,
  MAX_QUEUE_SIZE: 50,

  // تخزين نتائج التحليل مؤقتاً (نفس الرابط خلال 10 دقائق لا يعاد تحليله)
  ANALYZE_CACHE_TTL_SEC: 600,

  // حد معدل الطلبات لكل IP — يحمي من الضغط والسكربتات
  RATE_LIMIT_ANALYZE_PER_MIN: 12,
  RATE_LIMIT_DOWNLOAD_PER_MIN: 8,
  // حد معدل إضافي لكل (IP + deviceId) — يمنع استنزاف المحاولات بتزوير الترويسة
  RATE_LIMIT_QUOTA_PER_MIN: 30,
  RATE_LIMIT_DEVICE_DOWNLOAD_PER_MIN: 6,
  RATE_LIMIT_ADS_PER_MIN: 10,
  // ═══ حماية إضافية من تزوير X-Device-Id: أقصى عدد أجهزة «جديدة»
  // مسموح لها بالتسجيل يومياً من نفس الـ IP (UTC) — الجهاز المعروف
  // مسبقاً لا يُحتسب، الحد يصيب المحاولات الوهمية حصراً
  RATE_LIMIT_NEW_DEVICES_PER_IP_PER_DAY: 8,

  // مهلة التحميل الواحد
  DOWNLOAD_TIMEOUT_SEC: 900,

  // الجودات المعروضة للفيديو والصوت — قائمة موسّعة بطلب «خيارات كثيرة»:
  // تُعرض كأزرار فقط إن كانت متاحة فعلاً للرابط (عالية: 4K ثم 2K ثم 1080p…)
  VIDEO_HEIGHTS: [2160, 1440, 1080, 720, 480, 360, 240] as number[],
  AUDIO_BR: [320, 192, 128] as number[],

  // وضع المعاينة التجريبي (بيئة التطوير فقط — انظر .env.example)
  DEMO_FALLBACK: process.env.DEMO_FALLBACK === "1",

  // cookies اختيارية لمنصات تتطلب تسجيل دخول (يوتيوب على IP الخوادم)
  YTDLP_COOKIES_FILE: process.env.YTDLP_COOKIES_FILE || "",

  // ═══ الإعلانات الحقيقية — جاهزة للربط لاحقاً ═══
  // ضع المفاتيح في .env.local عند التسجيل في Adsterra أو PropellerAds
  ADS: {
    PROVIDER: process.env.AD_PROVIDER || "", // 'adsterra' | 'propellerads' | ''
    BANNER_KEY: process.env.AD_BANNER_KEY || "",
    SOCIAL_BAR_KEY: process.env.AD_SOCIAL_BAR_KEY || "",
    POPUNDER_KEY: process.env.AD_POPUNDER_KEY || "",
  },

  // ═══ مزوّد الإعلانات للعميل — الخادم يقرر ما يعمل به التطبيق ═══
  // القيم المقبولة: 'startio' | 'webview' | 'admob' | 'disabled'
  // فارغ = كشف تلقائي: كود ويب مُعد → webview، وإلا disabled
  // ويُعدّل في أي وقت من لوحة المالك دون إعادة نشر:
  //   POST /api/admin/ads-config {"provider": "startio", ...}
  AD_PROVIDER_MODE: (process.env.AD_PROVIDER_MODE || "").trim().toLowerCase(),

  // ═══ Start.io SDK (بديل AdMob خارج Google Play) ═══
  // معرّف التطبيق من developers.start.io — ليس سراً (يُضمن في APK عادة)،
  // لكن إدارته من الخادم تتيح تبديله دون إعادة بناء التطبيق
  STARTIO_APP_ID: (process.env.STARTIO_APP_ID || "").trim(),

  // ═══ S2S Postback — الخيار الأقوى للتحقق من الشبكة الإعلانية ═══
  // سر HMAC-SHA256 لتوقيع روابط المكافأة الخادمية. اتركه فارغاً
  // لتعطيل مسار postback نهائياً (المسار العادي بالجلسة يبقى عاملاً)
  // توليد: python3 -c "import secrets; print(secrets.token_urlsafe(32))"
  AD_S2S_SECRET: (process.env.AD_S2S_SECRET || "").trim(),

  // ═══ الإعلان البديل (ويب: Adsterra / Monetag خارج Google Play) ═══
  // كود الشبكة (وسم <script>/<iframe> أو رابط Smart Direct) — قيمة أولية،
  // ويُعدّل لاحقاً من لوحة المالك الخادمية:
  //   POST /api/admin/ads-config (Authorization: Bearer ADMIN_TOKEN)
  // العميل يسحب الإعداد من الخادم دائماً — لا إعلان مُعد = لا مكافأة إطلاقاً
  WEB_AD_CODE: process.env.AD_WEB_CODE || "",
  WEB_AD_DURATION_SEC: 15,

  // ═══ لوحة المالك الخادمية ═══
  // رمز حقيقي على الخادم (وليس داخل التطبيق) — استخدم رمزاً طويلاً عشوائياً
  ADMIN_TOKEN: process.env.ADMIN_TOKEN || "",
} as const;

export type Config = typeof CONFIG;
