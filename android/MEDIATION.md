# دليل وساطة الإعلانات (AdMob Mediation)

رفع نسبة توفر الإعلانات (Fill Rate) عبر دمج شبكات إضافية بجانب AdMob.
عند غياب إعلان AdMob، تتولى الوساطة عرض إعلان من شبكة أخرى **داخل نفس
الوحدة المكافئة** — وبنفس آلية التحقق SSV الموجودة، دون أي تغيير في الكود.

## 1) تفعيل الوساطة في حساب AdMob

1. افتح [AdMob Console] → Mediation → إنشاء Mediation Group
   (Rewarded, Android).
2. أضف وحدتك المكافئة الحقيقية (release) للمجموعة.
3. أضف مصادر الإعلانات (Ad sources) مع معرّفات الحسابات:
   - **AppLovin**: أنشئ حساباً في applovin.com → App ID → أضفه هنا
   - **Unity Ads**: Game ID + Placement ID من dashboard.unity3d.com
4. كل شبكة تعطيك **معرّف وحدة وساطة** يُدخل في الخطوة 2 أدناه.

## 2) إضافة الاعتمادات في `android/app/build.gradle.kts`

أضف داخل `dependencies` (مثال AppLovin + Unity Ads عبر وساطة AdMob):

```kotlin
    // ─── وساطة AdMob: ألغِ التعليق عند إعداد المجموعة في لوحة AdMob ───
    // AppLovin (SDK + مهايئ وساطة AdMob)
    implementation("com.applovin:applovin-sdk:12.4.3")
    implementation("com.google.android.gms:play-services-ads-mediation-applovin:12.4.3.0")
    // Unity Ads (مهايئ وساطة AdMob — يجلب SDK تلقائياً)
    implementation("com.google.android.gms:play-services-ads-mediation-unity:5.4.0.0")
```

لا حاجة لأي تعديل في `AdManager` — الوساطة تعمل داخل نفس استدعاء
`RewardedAd.load()`، ومكافآتها تصل بنفس استدعاء SSV الخادمي مع
`ad_network` المميّز لكل شبكة.

> ملاحظة: لاحظ أن AppLovin قد يحتاج `AppLovinSdk.setPrivacySettings`
> للموافقة على الإعلانات المخصّصة حسب سياساتك — راجع توثيقهم.

## 3) اختبار

- استخدم معرّفات الاختبار الرسمية أثناء التطوير (مفعّلة في buildType
  debug) وأضف معرّفات اختبار كل شبكة وساطة في لوحة AdMob.
- تأكد من ظهور إعلان الشبكة الثانية بتعطيل AdMob مؤقتاً في المجموعة.
