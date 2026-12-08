package com.videodownloader.app.ui.screens

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.videodownloader.app.BuildConfig
import com.videodownloader.app.ads.AdManager
import com.videodownloader.app.data.prefs.AppPrefs
import com.videodownloader.app.ui.MainViewModel

// ═══════════════════════════════════════════════════════
// شاشة الإعدادات — للمالك فقط (تُفتح بالإيماءة السرية + رمز PIN):
// المظهر + تغيير رمز المالك + عنوان الخادم + كود الإعلان + حالة الحصة + حول
// ═══════════════════════════════════════════════════════

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val themeMode by vm.themeMode.collectAsState()
    val quota by vm.quota.collectAsState()
    val context = LocalContext.current
    val serverUrl = remember { mutableStateOf(vm.currentBaseUrl()) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "الإعدادات",
            style = MaterialTheme.typography.headlineMedium
        )

        // ─── المظهر ───
        SectionCard(title = "المظهر") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = themeMode == AppPrefs.THEME_SYSTEM,
                    onClick = { vm.setThemeMode(AppPrefs.THEME_SYSTEM) },
                    label = { Text("النظام") }
                )
                FilterChip(
                    selected = themeMode == AppPrefs.THEME_LIGHT,
                    onClick = { vm.setThemeMode(AppPrefs.THEME_LIGHT) },
                    label = { Text("فاتح") }
                )
                FilterChip(
                    selected = themeMode == AppPrefs.THEME_DARK,
                    onClick = { vm.setThemeMode(AppPrefs.THEME_DARK) },
                    label = { Text("داكن") }
                )
            }
        }

        // ─── تغيير رمز المالك ───
        SectionCard(title = "رمز المالك") {
            Text(
                text = "الرمز المطلوب لفتح هذه الشاشة من الإيماءة السرية (7 نقرات على العنوان)",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            var newPin by remember { mutableStateOf("") }
            OutlinedTextField(
                value = newPin,
                onValueChange = { newPin = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("رمز جديد (4 أرقام على الأقل)") }
            )
            Button(
                onClick = {
                    if (newPin.trim().length >= 4) {
                        vm.setOwnerPin(newPin)
                        newPin = ""
                        Toast.makeText(context, "تم تغيير الرمز", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(context, "الرمز قصير جداً — 4 أحرف على الأقل", Toast.LENGTH_SHORT).show()
                    }
                }
            ) { Text("حفظ الرمز الجديد") }
        }

        // ─── عنوان الخادم ───
        SectionCard(title = "عنوان الخادم") {
            Text(
                text = "رابط تطبيق الويب المنشور على Render — يجب أن يبدأ بـ https",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = serverUrl.value,
                onValueChange = { serverUrl.value = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("https://your-app.onrender.com") }
            )
            Button(
                onClick = {
                    val ok = vm.updateBaseUrl(serverUrl.value)
                    Toast.makeText(
                        context,
                        if (ok) "حُفظ عنوان الخادم" else "الرابط غير صالح — يجب أن يبدأ بـ http/https",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            ) { Text("حفظ العنوان") }
        }

        // ─── كود الإعلان الحقيقي (Adsterra / PropellerAds) ───
        SectionCard(title = "كود الإعلان (Adsterra / PropellerAds)") {
            Text(
                text = "الصق كود وحدتك الإعلانية من لوحة شبكتك — وسم <script> أو <iframe> كاملاً، " +
                    "أو رابط Adsterra Smart Direct المباشر. يظهر فوراً داخل نافذة «مشاهدة إعلان». " +
                    "اتركه فارغاً ليعمل العدّاد المحايد.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            var adCode by remember { mutableStateOf(vm.currentAdCode()) }
            OutlinedTextField(
                value = adCode,
                onValueChange = { adCode = it },
                modifier = Modifier.fillMaxWidth().height(140.dp),
                placeholder = { Text("<script src='//…'>…</script> أو https://…") }
            )
            Button(
                onClick = {
                    vm.setAdCode(adCode)
                    Toast.makeText(
                        context,
                        if (adCode.isBlank()) "أُلغيت المساحة الإعلانية — سيعمل العدّاد المحايد"
                        else "حُفظ كود الإعلان — سيظهر في نافذة مشاهدة الإعلان",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            ) { Text("حفظ كود الإعلان") }
        }

        // ─── حالة الحصة ───
        SectionCard(title = "حالة الحساب") {
            Text(
                text = "المحاولات المتاحة: ${quota?.totalAttempts ?: "—"}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "المحاولة المجانية: " + when {
                    quota?.freeAvailable == true -> "متاحة الآن"
                    quota?.resetsAtMs != null -> "تتجدد بعد اكتمال 24 ساعة من آخر تحميل مجاني"
                    else -> "—"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "الإعلانات اليوم: ${vm.adsWatchedToday()} / ${AdManager.DAILY_CAP}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = { vm.refreshQuota() }) { Text("تحديث الحالة") }
        }

        // ─── حول التطبيق ───
        SectionCard(title = "حول التطبيق") {
            Text(
                text = "محمّل الفيديو ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "تحميل فيديو وصوت (MP4/MP3) من جميع المنصات عبر الخادم — " +
                    "محاولة مجانية واحدة كل 24 ساعة لكل جهاز، وإعلان 15 ثانية لكل محاولة إضافية. " +
                    "الحد الأقصى لحجم الملف 500 ميجابايت.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            content()
        }
    }
}
