# مجلد مفاتيح التوقيع — محلي حصراً

هذا المجلد لا يُرفع إلى المستودع إطلاقاً: `.gitignore` يتجاهل كل محتوياته
ما عدا هذا الملف.

السبب: مفتاح توقيع release كان موجوداً سابقاً في المستودع بصيغة base64
(`release.keystore.b64`) مع كلمات سرّه الصريحة في `app/build.gradle.kts`
والمستودع عام — أي أن أي شخص كان يستطيع بناء APK موقّع بنفس توقيع
التطبيق، خطر مباشر على مسار التحديث داخل التطبيق.

## ماذا تضع هنا؟

ملف مفتاح release باسم ثابت:

```
keystore/release.keystore
```

وقيم الاعتماد في `android/local.properties` (متجاهَل أيضاً — أنشئه إن
لم يكن موجوداً):

```properties
vd.storePassword=<كلمة سر المخزن>
vd.keyPassword=<كلمة سر المفتاح>
vd.keyAlias=videodownloader
```

بديل متغيرات البيئة في CI:
`VD_STORE_PASSWORD` · `VD_KEY_PASSWORD` · `VD_KEY_ALIAS`.

غياب ملف المفتاح أو أي قيمة من القيم = يخرج `assembleRelease` غير
موقّع (`app-release-unsigned.apk`) والبناء ينجح كالمعتاد — لا انهيار في CI.

## استعادة المفتاح من النسخة المحلية

إن لم يعد لديك الملف الأصلي محلياً بعد سحب أحدث المستودع، يمكن
استعادته من تاريخ git (قبل أي مسح للتاريخ) ثم نسخه فوراً لمكان آمن
خارج المستودع:

```bash
git show HEAD~1:android/keystore/release.keystore.b64 | base64 -d \
  > android/keystore/release.keystore
```

## قرار دوران المفتاح (مطلوب من المالك)

لأن المفتاح وكلماته كانا علنيين في مستودع عام، العلاج الجذري الوحيد
هو توليد مفتاح جديد:

```bash
keytool -genkeypair -v -keystore release.keystore \
  -alias videodownloader -keyalg RSA -keysize 2048 -validity 10000
```

- **تبعات الدوران**: أندرويد يرفض تحديثاً بتوقيع مختلف — المستخدمون
  الحاليون يحتاجون إلغاء تثبيت/تثبيت مرة واحدة. بعد البناء حدّث رابط
  APK في `/api/version` على الخادم.
- **البديل** (أضعف): إبقاء المفتاح القديم ومسح الملف من تاريخ git
  (git filter-repo + force push) — لكن أي استنساخ سابق للمستودع يبقى
  بحوزة من حصل عليه.
