# تطبيق أندرويد — محمّل الفيديو (Kotlin)

تطبيق أندرويد أصلي بلغة **Kotlin** و Jetpack Compose يتصل بنفس خادم تطبيق الويب
(`webapp/`) ويطبّق نفس النموذج التجاري حرفياً:

- **محاولة مجانية واحدة كل 24 ساعة لكل جهاز** — معرّف الجهاز يُولَّد محلياً
  ويُرسل مع كل طلب، والتحقق يتم على الخادم (لا يمكن التلاعب به من التطبيق).
- **شاهد إعلاناً 15 ثانية ← محاولة إضافية** — إعلان AdMob مكافئ عند توفره،
  وإلا عدّاد احتياطي داخل التطبيق (نقطة ربط جاهزة لشبكتي Adsterra / PropellerAds).
- **حماية مطابقة للخادم**: فاصل ≥ 20 ثانية بين مكافأتين + سقف 20 إعلاناً يومياً.
- **جودات**: MP4 (360p / 480p / 720p / 1080p حسب المتاح) و MP3 (320 / 128 kbps)
  مع حجم تقديري لكل جودة قبل التحميل.
- **الحد الأقصى 500 ميجابايت** — مفروض من الخادم (yt-dlp `--max-filesize`).
- **سجل تحميلات محلي** (Room) يبقى بعد إغلاق التطبيق مع فتح الملف بمشغّل النظام.
- **وضع داكن/فاتح** تلقائي حسب النظام + خيار يدوي، وواجهة عربية RTL بالكامل.

## المتطلبات

| الأداة | الإصدار |
| --- | --- |
| Android Studio | Koala 2024.1 أو أحدث |
| JDK | 17 |
| Gradle | 8.6 (يُنزَّل تلقائياً حسب `gradle-wrapper.properties`) |
| Android SDK | Compile 34 / Min 24 / Target 34 |

> ملاحظة: مجلد `gradle/wrapper/` يحتوي خصائص الإصدار فقط. عند فتح المشروع
> لأول مرة سيتولى Android Studio تنزيل Gradle 8.6 تلقائياً، أو نفّذ يدوياً:
> `gradle wrapper --gradle-version 8.6` ثم `./gradlew build`.

## الإعداد قبل البناء (خطوتان فقط)

### 1) عنوان الخادم
افتح `app/build.gradle.kts` وعدّل:

```kotlin
buildConfigField("String", "API_BASE_URL", "\"https://your-app.onrender.com\"")
```

ضع رابط خدمة الويب بعد نشرها على Render (انظر الجذر `render.yaml`
و`webapp/README.md`). يمكن تغيير العنوان لاحقاً من داخل التطبيق:
**الإعدادات ← عنوان الخادم**.

### 2) الإعلانات (AdMob)
في `app/build.gradle.kts`:

```kotlin
// وحدة الإعلان المكافئ — القيمة الحالية وحدة اختبار رسمية من Google
buildConfigField("String", "ADMOB_REWARDED_ID", "\"ca-app-pub-3940256099942544/5224354917\"")

// معرّف التطبيق في manifest — استبدله بمعرّفك من console.admob.com
manifestPlaceholders["ADMOB_APP_ID"] = "ca-app-pub-3940256099942544~3347511713"
```

الأرقام الحالية هي وحدات **اختبار** من Google — تعمل فوراً دون تسجيل.
عند النشر: أنشئ تطبيقاً في AdMob، فعّل **Rewarded**، ثم استبدل القيمتين.

لربط Adsterra / PropellerAds بدل AdMob (أو إلى جانبه):
استبدل صندوق «المساحة الإعلانية» في
`ui/components/AdCountdownDialog.kt` بـ WebView يعرض وحدتك،
وأضف تحقق الإكمال (S2S Postback) في `/api/ad-reward` على الخادم.
النقطة موضحة بتعليقات في نفس الملف وفي `webapp/app/api/ad-reward/route.ts`.

## البناء

```bash
# نسخة تجريبية (Debug)
./gradlew assembleDebug
# الناتج: app/build/outputs/apk/debug/app-debug.apk

# نسخة النشر
./gradlew assembleRelease
# الناتج: app/build/outputs/apk/release/app-release-unsigned.apk
```

لنسخة النشر أضف توقيعاً في `app/build.gradle.kts`:

```kotlin
signingConfigs {
    create("release") {
        storeFile = file("release-key.jks")
        storePassword = "****"
        keyAlias = "video-downloader"
        keyPassword = "****"
    }
}
buildTypes { release { signingConfig = signingConfigs.getByName("release") } }
```

أو استخدم **Generate Signed App Bundle** من قائمة Build في Android Studio.

## الحصول على APK جاهز دون Android Studio

المستودع يحتوي على سير عمل GitHub Actions (`.github/workflows/build-apk.yml`)
يبني نسخة Debug تلقائياً عند أي تعديل على مجلد `android/`:

1. افتح تبويب **Actions** في المستودع واختر سير عمل **Build Android APK**
   (ينطلق تلقائياً مع هذا الطلب، أو اضغط **Run workflow** يدوياً).
2. عند انتهاء التشغيل حمّل `VideoDownloader-debug.apk` من قسم **Artifacts**.
3. انقل الملف إلى هاتفك وثبّته (فعّل «التثبيت من مصادر غير معروفة»).

> ملاحظة: النسخة المبنية عبر Actions تستخدم عنوان الخادم الافتراضي —
> يمكن تغييره بعد التثبيت من **الإعدادات ← عنوان الخادم** داخل التطبيق.

## بنية المشروع

```
android/
├── app/src/main/java/com/videodownloader/app/
│   ├── DownloaderApp.kt            # تهيئة التطبيق + AdMob
│   ├── MainActivity.kt             # نقطة الدخول
│   ├── ads/AdManager.kt            # الإعلان المكافئ + حماية الفاصل/السقف
│   ├── data/
│   │   ├── Models.kt               # نماذج متوافقة مع عقود API الخادم
│   │   ├── api/                    # Retrofit + فك رسائل الخطأ العربية
│   │   ├── local/HistoryDb.kt      # سجل التحميلات (Room)
│   │   ├── prefs/AppPrefs.kt       # معرّف الجهاز + الخادم + السمة
│   │   └── repo/DownloaderRepository.kt  # دورة التحميل الكاملة
│   └── ui/
│       ├── MainViewModel.kt        # آلة الحالات: تحليل←تحميل←إعلان←مكافأة
│       ├── components/AdCountdownDialog.kt  # عدّاد 15 ثانية (نقطة الربط)
│       ├── screens/                # الرئيسية · السجل · الإعدادات
│       └── theme/Theme.kt          # فاتح/داكن + ألوان الهوية
└── app/src/main/res/               # أيقونة، ثيمات، نصوص
```

## كيف تعمل دورة التحميل؟

1. `POST /api/analyze` — عرض العنوان والجودات المتاحة وأحجامها التقديرية.
2. `POST /api/download` — يستهلك محاولة أو يعيد **402 needAd**.
3. عند 402: إعلان AdMob (أو العدّاد) ← `POST /api/ad-reward` ← إعادة المحاولة
   تلقائياً بنفس الطلب.
4. `GET /api/job/{id}` كل 1.5 ثانية — نسبة التقدم والسرعة والوقت المتبقي.
5. عند `ready`: `GET /api/file/{id}` عبر **DownloadManager** الأصلي في أندرويد
   — حفظ في `Download/VideoDownloader/` مع إشعار نظام.
