# دليل الإعداد الأمني — بعد تعزيز الكوتا والمكافآت

هذا الملخص يشرح ما تغيّر، وما الذي يجب على المالك فعله لتشغيل كل
حماية بالكامل. تفاصيل الكود داخل التعليقات العربية في كل ملف.

## ما الذي أُصلح؟

| الثغرة | الحل المطبّق |
|---|---|
| تزوير `POST /api/ad-reward` | مكافأة AdMob تُمنح فقط عبر `GET /api/admob/ssv` بعد التحقق من توقيع Google الرقمي، ومنع Replay عبر `transaction_id` (7 أيام) |
| العدّاد المحايد يمنح مكافآت مجانية | أُلغي نهائياً — لا إعلان مُعد على الخادم = رسالة «لا يوجد إعلان متاح حالياً، حاول بعد قليل» بلا منح |
| تزوير `X-Device-Id` | حد معدل مزدوج لكل (IP + deviceId) على download/quota/ad-reward/ads/* + وحدة تحقق Firebase App Check جاهزة للتفعيل |
| العدادات المحلية (`vd_ads`) وح ساعة الجهاز | أُزيلت من التطبيق — الحد اليومي والفاصل يقاسان على الخادم UTC (`secondsUntilNextAd` و`adsWatchedToday` في /api/quota) |
| `DEFAULT_OWNER_PIN = "1234"` داخل التطبيق | حُذف نهائياً — إعدادات الإعلانات على الخادم: `POST /api/admin/ads-config` بمصادقة Bearer |
| معرّف AdMob الحقيقي في debug | debug = معرّفات الاختبار الرسمية `ca-app-pub-3940256099942544/…`، والمعرّفات الحقيقية في release حصراً |
| إغلاق إعلان AdMob ثم أخذ مكافأة من العدّاد | الإغلاق المبكر يعرض رسالة فقط — لا يفتح البديل ولا يمنح شيئاً |
| إعادة تحميل/نقر متكرر على الإعلان | backoff أسّي عند فشل preload (30 ث → 10 د) + عرض واحد في وقت واحد |

## خطوات التشغيل على Render (مطلوبة من المالك)

### 1. تفعيل AdMob SSV (بدونه لا تُمنح مكافآت AdMob إطلاقاً)

في [AdMob Console] → Ad units → وحدتك المكافئ (release) →
Server-side verification → callback URL، ضع:

```
https://video-downloader-1-938d.onrender.com/api/admob/ssv
```

لا خطوات أخرى — الخادم يجلب مفاتيح Google العامة تلقائياً
(RSA legacy + ECDSA v2) ويتحقق من كل استدعاء.

### 2. متغيرات البيئة على Render (Settings → Environment)

```
ADMIN_TOKEN=<رمز عشوائي طويل>
# توليد مثال: python3 -c "import secrets; print(secrets.token_urlsafe(32))"

# إعلان الويب البديل (اختياري — تركه فارغاً = لا مكافأة ويب)
AD_WEB_CODE=<وسم <script> أو <iframe> أو رابط Smart Direct>
```

بعدها يمكن تعديل كود الإعلان ومدته دون إعادة نشر:

```bash
curl -X POST https://video-downloader-1-938d.onrender.com/api/admin/ads-config \
  -H "Authorization: Bearer $ADMIN_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"code": "<script src=...></script>", "durationSec": 15}'
# GET بنفس الترويسة يعرض الحالة الحالية
```

### 3. Firebase App Check (اختياري — أقوى تحقق من هوية العميل)

1. أنشئ مشروعاً في [console.firebase.google.com] وسجّل تطبيق Android
   بمعرّف الحزمة `com.videodownloader.app` (بصمة SHA-256 لتوقيع release).
2. فعّل App Check بمزوّد Play Integrity.
3. أضف في Render:
   ```
   FIREBASE_PROJECT_ID=<معرّف المشروع>
   FIREBASE_PROJECT_NUMBER=<رقم المشروع>
   REQUIRE_APP_CHECK=1
   ```
4. جهة التطبيق (خطوة قادمة عند إعداد Firebase):
   - أضف `google-services.json` + إضافتي `firebase-appcheck-playintegrity`
   - أرسل التوكن في ترويسة `X-AppCheck-Token` مع كل طلب
   - قبل تفعيل REQUIRE_APP_CHECK=1 الخادم يعمل بدون الترويسة؛
     وأي توكن مقدّم غير صالح يُرفض دائماً (fail-closed).

## ملاحظات مهمة

- **APK البنود الحالية debug**: يستخدم معرّفات إعلانات الاختبار الرسمية
  (إعلانات تجريبية بلا إيراد) — للإيراد الفعلي ابنِ نسخة release موقّعة.
- **عنوان SSV يعمل مع تطبيق الويب أيضاً**: صفحة الويب تتحدّث لنفس
  نظام الجلسات — لا تنزعج من رسالة «لا يوجد إعلان متاح» قبل ضبط
  `AD_WEB_CODE` أو لوحة المالك.
- **الحد اليومي (20) والفاصل (20 ث)** يقاسان على الخادم — تغيير
  ساعة الجهاز أو مسح بيانات التطبيق لا يفيد.
- مكافآت SSV تتجاوز الفاصل الزمني (كل مشاهدة = إيراد فعلي) لكن تبقى
  مقيدة بالسقف اليومي.
