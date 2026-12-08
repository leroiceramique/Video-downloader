package com.videodownloader.app.data.prefs

import android.content.Context
import android.provider.Settings
import com.videodownloader.app.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.UUID

// ═══════════════════════════════════════════════════════
// تفضيلات التطبيق: معرّف الجهاز + عنوان الخادم + وضع السمة
// ═══════════════════════════════════════════════════════

class AppPrefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("vd_prefs", Context.MODE_PRIVATE)

    // ═══ معرّف الجهاز — ثابت لمدة تثبيت التطبيق، يطابق نمط الخادم ^[\w-]+$ ═══
    val deviceId: String by lazy {
        val saved = sp.getString(KEY_DEVICE, null)
        if (!saved.isNullOrBlank()) {
            saved
        } else {
            val androidId = Settings.Secure.getString(
                context.contentResolver, Settings.Secure.ANDROID_ID
            )
            val fresh = if (!androidId.isNullOrBlank() &&
                androidId.length in 8..64 &&
                androidId != "9774d56d682e549c"   // القيمة القديمة المعروفة للتكرار
            ) {
                androidId
            } else {
                UUID.randomUUID().toString()
            }
            sp.edit().putString(KEY_DEVICE, fresh).apply()
            fresh
        }
    }

    // ═══ عنوان الخادم (قابل للتعديل من الإعدادات) ═══
    var baseUrl: String
        get() = sp.getString(KEY_BASE_URL, null)?.takeIf { it.isNotBlank() }
            ?: BuildConfig.API_BASE_URL
        set(value) = sp.edit().putString(KEY_BASE_URL, value.trim()).apply()

    // ═══ وضع السمة: 0 النظام · 1 فاتح · 2 داكن ═══
    private val _themeMode = MutableStateFlow(sp.getInt(KEY_THEME, THEME_SYSTEM))
    val themeMode: StateFlow<Int> = _themeMode

    fun setThemeMode(mode: Int) {
        sp.edit().putInt(KEY_THEME, mode).apply()
        _themeMode.value = mode
    }

    // ═══ رمز المالك — يفتح شاشة الإعدادات المخفية فقط ═══
    // الافتراضي 1234 — يمكن تغييره من داخل الإعدادات بعد الفتح
    var ownerPin: String
        get() = sp.getString(KEY_OWNER_PIN, null)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_OWNER_PIN
        set(value) = sp.edit().putString(KEY_OWNER_PIN, value.trim()).apply()

    // ═══ كود الإعلان الحقيقي (Adsterra / PropellerAds) — للمالك فقط ═══
    // يُلصق من لوحة شبكة الإعلانات (وسم <script> أو <iframe> أو رابط مباشر)
    // ويُعرض داخل WebView في نافذة «مشاهدة إعلان»
    var adCodeHtml: String
        get() = sp.getString(KEY_AD_CODE, null)?.takeIf { it.isNotBlank() } ?: ""
        set(value) = sp.edit().putString(KEY_AD_CODE, value.trim()).apply()

    companion object {
        const val THEME_SYSTEM = 0
        const val THEME_LIGHT = 1
        const val THEME_DARK = 2
        const val DEFAULT_OWNER_PIN = "1234"

        private const val KEY_DEVICE = "device_id"
        private const val KEY_BASE_URL = "base_url"
        private const val KEY_THEME = "theme_mode"
        private const val KEY_OWNER_PIN = "owner_pin"
        private const val KEY_AD_CODE = "ad_code_html"
    }
}
