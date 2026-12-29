# ═══ قواعد Kotlinx Serialization ═══
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**

-keep,includedescriptorclasses class com.videodownloader.app.**$$serializer { *; }
-keepclassmembers class com.videodownloader.app.** {
    *** Companion;
}
-keepclasseswithmembers class com.videodownloader.app.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# ═══ Retrofit ═══
-keepattributes Signature, Exceptions
-keepclassmembers,allowshrinking,allowobfuscation interface * {
    @retrofit2.http.* <methods>;
}
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**

# ═══ AdMob ═══
-keep class com.google.android.gms.ads.** { *; }

# ═══ Start.io (inapp-sdk) — قواعد إلزامية من توثيق الشبكة ═══
-keep class com.startapp.** { *; }
-keep class com.truenet.** { *; }
-keepattributes Exceptions, InnerClasses, Signature, Deprecated, SourceFile, LineNumberTable, *Annotation*, EnclosingMethod
-dontwarn android.webkit.JavascriptInterface
-dontwarn com.startapp.**
-dontwarn org.jetbrains.annotations.**
