import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.serialization")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.videodownloader.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.videodownloader.app"
        minSdk = 24
        targetSdk = 34
        versionCode = 8
        versionName = "1.5.0"

        // ═══════════════════════════════════════════════════════════
        // الإعدادات المهمة:
        // 1) API_BASE_URL: رابط تطبيق الويب المنشور على Render
        // 2) معرّفات AdMob: debug = معرّفات الاختبار الرسمية من
        //    Google، وrelease يُعاد تعريفها أدناه بالمعرّفات الحقيقية
        //    حصراً — حماية حساب AdMob من النقرات غير الصالحة أثناء
        //    التطوير وضمان فصل البيئتين. التطبيق لا يعتمد على AdMob
        //    إلا عند أمر الخادم (provider=admob) بعد النشر على متجر رسمي
        // ═══════════════════════════════════════════════════════════
        buildConfigField("String", "API_BASE_URL", "\"https://video-downloader-1-938d.onrender.com\"")
        // وحدة الاختبار الرسمية للمكافئ من Google — debug فقط
        buildConfigField(
            "String",
            "ADMOB_REWARDED_ID",
            "\"ca-app-pub-3940256099942544/5224354917\""
        )
        // معرّف تطبيق AdMob للاختبار الرسمي — debug فقط
        manifestPlaceholders["ADMOB_APP_ID"] =
            "ca-app-pub-3940256099942544~3347511713"
    }

    signingConfigs {
        create("release") {
            // ═══════════════════════════════════════════════════════
            // مفاتيح التوقيع لا تُخزّن في المستودع إطلاقاً (إصلاح تسريب):
            //   • ملف المفتاح: android/keystore/release.keystore
            //     (متجاهَل في .gitignore — انظر keystore/README.md)
            //   • كلمات السر: local.properties أو متغيرات البيئة
            //     VD_STORE_PASSWORD / VD_KEY_PASSWORD / VD_KEY_ALIAS
            // غياب أيٍّ منها = إخراج release غير موقّع والبناء ينجح
            // كالمعتاد — لا انهيار في CI ولا سرّ في المستودع
            // ═══════════════════════════════════════════════════════
            val ksFile = file("../keystore/release.keystore")
            val localProps = Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            fun vdCred(envKey: String, propKey: String): String? =
                System.getenv(envKey)?.takeIf { it.isNotBlank() }
                    ?: localProps.getProperty(propKey)?.takeIf { it.isNotBlank() }

            val storePass = vdCred("VD_STORE_PASSWORD", "vd.storePassword")
            val keyPass = vdCred("VD_KEY_PASSWORD", "vd.keyPassword")
            if (ksFile.exists() && storePass != null && keyPass != null) {
                storeFile = ksFile
                storePassword = storePass
                keyAlias = vdCred("VD_KEY_ALIAS", "vd.keyAlias") ?: "videodownloader"
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // المعرّفات الحقيقية — release فقط (تُعيد تعريف قيم debug)
            buildConfigField(
                "String",
                "ADMOB_REWARDED_ID",
                "\"ca-app-pub-4923241032495065/2823089860\""
            )
            manifestPlaceholders["ADMOB_APP_ID"] =
                "ca-app-pub-4923241032495065~4696116725"
            // يوقّع فقط عند توفر المفتاح والقيم معاً — وإلا يخرج APK غير موقّع
            if (signingConfigs.getByName("release").storeFile != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures {
        compose = true
        buildConfig = true
    }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.14" }

    packaging {
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.06.00")
    implementation(composeBom)

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.3")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.navigation:navigation-compose:2.7.7")
    implementation("io.coil-kt:coil-compose:2.6.0")

    // الشبكة — نفس عقود API تطبيق الويب
    implementation("com.squareup.retrofit2:retrofit:2.11.0")
    implementation("com.squareup.retrofit2:converter-kotlinx-serialization:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("com.squareup.okhttp3:logging-interceptor:4.12.0")

    // سجل التحميلات المحلي
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // ═══ Start.io SDK — المزوّد الأساسي خارج Google Play ═══
    // فيديو مكافئ + Interstitial بديل؛ التهيئة تتم بمعرّف التطبيق
    // القادم من الخادم (GET /api/ads/config → startioAppId) ولا
    // يُفعّل SDK إلا عند أمر الخادم (provider=startio)
    // v5.3.1 — آخر إصدار يدعم compileSdk 34 (الإصدارات 5.3.2+ تتطلب compileSdk 36)
    implementation("com.startapp:inapp-sdk:5.3.1")

    // AdMob المكافئ — مكافأته تُتحقّق خادمياً عبر SSV، ولا يُهيّأ
    // إلا عند أمر الخادم (provider=admob) بعد النشر على متجر رسمي
    // (خيارات ServerSideVerificationOptions في AdManager + /api/admob/ssv)
    implementation("com.google.android.gms:play-services-ads:23.2.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
