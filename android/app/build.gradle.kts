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
        versionCode = 1
        versionName = "1.0.0"

        // ═══════════════════════════════════════════════════════════
        // الإعدادات المهمة — عدّل قبل البناء:
        // 1) API_BASE_URL: رابط تطبيق الويب المنشور على Render
        // 2) ADMOB_REWARDED_ID: وحدة الإعلان المكافئ من حساب AdMob
        //    (القيمة الحالية = وحدة اختبار رسمية من Google)
        // ═══════════════════════════════════════════════════════════
        buildConfigField("String", "API_BASE_URL", "\"https://your-app.onrender.com\"")
        buildConfigField(
            "String",
            "ADMOB_REWARDED_ID",
            "\"ca-app-pub-3940256099942544/5224354917\""
        )
        // معرّف تطبيق AdMob — استبدله بمعرّفك الحقيقي عند التسجيل
        manifestPlaceholders["ADMOB_APP_ID"] =
            "ca-app-pub-3940256099942544~3347511713"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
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
    val composeBom = platform("androidx.compose:compose-bom:2024.06.01")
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

    // الإعلان المكافئ (15 ثانية → محاولة إضافية)
    implementation("com.google.android.gms:play-services-ads:23.2.0")

    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    debugImplementation("androidx.compose.ui:ui-tooling")
}
