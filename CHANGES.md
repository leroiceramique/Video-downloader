# تقرير تحليل وتحديثات Video-downloader-fixed (2).zip

## الملفات المعدّلة (9 ملفات) — من ملف Drive
| # | الملف | طبيعة الإصلاح |
|---|-------|----------------|
| 1 | android/.../AndroidManifest.xml | تسجيل FileProvider لتثبيت التحديثات من داخل التطبيق |
| 2 | android/.../data/api/ApiClient.kt | توحيد عنوان الخادم قبل فحص الكاش — كان الكاش لا يُستخدم أبداً عند غياب `/` النهائية |
| 3 | android/.../repo/DownloaderRepository.kt | نقل معالجة 402 داخل try + إعادة رمي CancellationException + حماية claimAdReward من الأعطال |
| 4 | android/.../ui/MainViewModel.kt | تتبع مهمة الاستقصاء وإلغاؤها قبل بدء جديدة وعند cancelJob + تمييز مكافأة AdMob عن العدّاد |
| 5 | android/.../ui/screens/HomeScreen.kt | علم earned يمنع فتح نافذة العدّاد بعد نجح AdMob فعلاً |
| 6 | webapp/lib/queue.ts | إعادة كتابة pump بحلقة while — كانت راية العاملة قد تُصفَّر مبكراً فتعطل معالجة الطابور |
| 7 | webapp/lib/ytdlp.ts | --no-check-certificates دائماً + إصلاح إزالة الرابط في إعادة المحاولة + استبعاد ملفات .ytdl/.temp |
| 8 | README.md | قسم «الحصول على APK جاهز دون Android Studio» + إصلاح مرجع staging/ وإملاء |
| 9 | .gitignore | في الملف الأصلي من Drive أنماط Python فقط — هنا مدموجة مع أنماط أندرويد الموجودة بالمستودع |

## إصلاحات إضافية اكتشفها الفحص (خارج ملف Drive)
- HomeScreen.kt كان يستخدم Modifier.size(20.dp) دون استيراد androidx.compose.foundation.layout.size
  في النسختين (repo وzip) — التجميع كان سيفشل. أُضيف الاستيراد.
- build-apk.yml موجود في جذر المستودع بينما GitHub يتطلب .github/workflows/ ليعمل سير العمل —
  نُقل إلى مكانه الصحيح كما هو (محتواه سليم، بما فيه سطر
  branches: [main, master, "feature/**"]).
- __pycache__/bot.cpython-311.pyc في الملف المضغوط: أثر بناء مؤقت — استُبعد من الرفع.

## التطبيق على المستودع محلياً
    git apply Video-downloader-updates.patch
    git add -A && git commit -m "Apply fixed build from Drive review"
    git push origin main
