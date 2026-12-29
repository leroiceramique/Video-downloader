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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Done
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.videodownloader.app.BuildConfig
import com.videodownloader.app.ads.AdManager
import com.videodownloader.app.data.prefs.AppPrefs
import com.videodownloader.app.ui.MainViewModel
import kotlinx.coroutines.delay

// ═══════════════════════════════════════════════════════
// شاشة الإعدادات — المظهر + رمز المالك + عنوان الخادم + كود الإعلان + حالة الحساب + حول
// مبدأ الواجهة: كل قسم يعرض «القيمة المحفوظة حالياً» تحت الحقل،
// ويبدّل زر الحفظ فوراً إلى «تم الحفظ» بلون أخضر لمدة قصيرة،
// حتى يرى المستخدم بوضوح أن كل تعديل يُخزَّن فعلاً على الجهاز.
// ═══════════════════════════════════════════════════════

private const val SAVE_FEEDBACK_MS = 2500L
private val SavedGreen = Color(0xFF2E7D32)

@Composable
fun SettingsScreen(vm: MainViewModel) {
    val themeMode by vm.themeMode.collectAsState()
    val quota by vm.quota.collectAsState()
    val context = LocalContext.current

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
        Text(
            text = "كل ما تحفظه هنا يُخزَّن على الجهاز فوراً ويبقى بعد إغلاق التطبيق. " +
                "القيمة المخزّنة فعلاً تظهر تحت كل حقل.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // ─── المظهر — تُحفظ فوراً دون زر ───
        SectionCard(title = "المظهر", hint = "الاختيار يُطبَّق ويُحفظ فوراً — دون زر حفظ") {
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
            SavedLine(text = "الوضع المطبَّق الآن: ${themeLabel(themeMode)}")
        }

        // ─── عنوان الخادم ───
        var serverUrl by remember { mutableStateOf(vm.currentBaseUrl()) }
        var serverSaved by remember { mutableStateOf(false) }
        AutoReset(saved = serverSaved) { serverSaved = false }
        val serverValid = serverUrl.trim().startsWith("https://") ||
            serverUrl.trim().startsWith("http://")
        SectionCard(
            title = "عنوان الخادم",
            hint = "رابط خدمة Render — يبدأ بـ https ويُحفظ بدون / في النهاية"
        ) {
            OutlinedTextField(
                value = serverUrl,
                onValueChange = {
                    serverUrl = it
                    serverSaved = false
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("https://your-app.onrender.com") },
                isError = serverUrl.isNotBlank() && !serverValid,
                supportingText = {
                    if (serverUrl.isNotBlank() && !serverValid) {
                        Text("الرابط غير صالح — يجب أن يبدأ بـ http:// أو https://")
                    }
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SaveButton(
                    text = "حفظ العنوان",
                    saved = serverSaved,
                    enabled = serverValid,
                    onClick = {
                        val ok = vm.updateBaseUrl(serverUrl)
                        if (ok) {
                            serverUrl = vm.currentBaseUrl()
                            serverSaved = true
                            Toast.makeText(context, "حُفظ عنوان الخادم", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                context,
                                "الرابط غير صالح — يجب أن يبدأ بـ http/https",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                )
                TextButton(onClick = {
                    vm.updateBaseUrl(BuildConfig.API_BASE_URL)
                    serverUrl = vm.currentBaseUrl()
                    serverSaved = true
                    Toast.makeText(context, "عُدنا إلى العنوان الافتراضي", Toast.LENGTH_SHORT).show()
                }) { Text("استعادة الافتراضي") }
            }
            SavedLine(text = "المحفوظ حالياً: ${vm.currentBaseUrl()}")
        }

        // ─── رمز المالك ───
        var newPin by remember { mutableStateOf("") }
        var pinSaved by remember { mutableStateOf(false) }
        AutoReset(saved = pinSaved) { pinSaved = false }
        SectionCard(
            title = "رمز المالك",
            hint = "الرمز المطلوب لفتح هذه الشاشة (الافتراضي 1234) — 4 خانات على الأقل"
        ) {
            OutlinedTextField(
                value = newPin,
                onValueChange = {
                    newPin = it
                    pinSaved = false
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text("رمز جديد (4 خانات على الأقل)") }
            )
            SaveButton(
                text = "حفظ الرمز الجديد",
                saved = pinSaved,
                enabled = newPin.trim().length >= 4,
                onClick = {
                    vm.setOwnerPin(newPin)
                    newPin = ""
                    pinSaved = true
                    Toast.makeText(context, "تم تغيير رمز المالك", Toast.LENGTH_SHORT).show()
                }
            )
            SavedLine(text = "الرمز الحالي محفوظ على الجهاز — سيُطلَب عند الفتح القادم")
        }

        // ─── كود الإعلان الحقيقي (Adsterra / PropellerAds) ───
        var adCode by remember { mutableStateOf(vm.currentAdCode()) }
        var adSaved by remember { mutableStateOf(false) }
        AutoReset(saved = adSaved) { adSaved = false }
        SectionCard(
            title = "كود الإعلان (Adsterra / PropellerAds)",
            hint = "الصق وسم <script> أو <iframe> كاملاً أو رابط Smart Direct. " +
                "اتركه فارغاً ليعمل العدّاد المحايد."
        ) {
            OutlinedTextField(
                value = adCode,
                onValueChange = {
                    adCode = it
                    adSaved = false
                },
                modifier = Modifier.fillMaxWidth().height(140.dp),
                placeholder = { Text("<script src='//…'>…</script> أو https://…") }
            )
            SaveButton(
                text = "حفظ كود الإعلان",
                saved = adSaved,
                onClick = {
                    vm.setAdCode(adCode)
                    adSaved = true
                    Toast.makeText(
                        context,
                        if (adCode.isBlank()) "أُلغيت المساحة الإعلانية — سيعمل العدّاد المحايد"
                        else "حُفظ كود الإعلان — سيظهر في نافذة مشاهدة الإعلان",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            )
            SavedLine(
                text = if (vm.currentAdCode().isBlank())
                    "المحفوظ حالياً: بدون كود — عدّاد محايد"
                else
                    "المحفوظ حالياً: كود بحجم ${vm.currentAdCode().length} حرف"
            )
        }

        // ─── حالة الحساب ───
        SectionCard(title = "حالة الحساب") {
            Text(
                text = "المحاولات المتاحة: ${quota?.totalAttempts ?: "غير معروفة بعد"}",
                style = MaterialTheme.typography.bodyMedium
            )
            Text(
                text = "المحاولة المجانية: " + when {
                    quota?.freeAvailable == true -> "متاحة الآن"
                    quota?.resetsAtMs != null -> "تتجدد بعد اكتمال 24 ساعة من آخر تحميل مجاني"
                    else -> "غير معروفة — اضغط تحديث الحالة"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "الإعلانات اليوم: ${vm.adsWatchedToday()} / ${AdManager.DAILY_CAP}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            TextButton(onClick = {
                vm.refreshQuota()
                Toast.makeText(context, "جارٍ تحديث الحالة من الخادم…", Toast.LENGTH_SHORT).show()
            }) { Text("تحديث الحالة") }
            Text(
                text = "إن بقيت الحالة «غير معروفة» فتأكد من عنوان الخادم أعلاه — " +
                    "يجب أن يكون رابط خدمة Render الصحيح.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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

/** يعيد حالة «تم الحفظ» إلى الوضع العادي تلقائياً بعد مدة قصيرة */
@Composable
private fun AutoReset(saved: Boolean, onReset: () -> Unit) {
    LaunchedEffect(saved) {
        if (saved) {
            delay(SAVE_FEEDBACK_MS)
            onReset()
        }
    }
}

/** زر الحفظ الموحّد — يتحول إلى «تم الحفظ» بلون أخضر مع علامة صح فور النجاح */
@Composable
private fun SaveButton(
    text: String,
    saved: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        colors = if (saved) {
            ButtonDefaults.buttonColors(containerColor = SavedGreen)
        } else {
            ButtonDefaults.buttonColors()
        }
    ) {
        if (saved) {
            Icon(
                imageVector = Icons.Filled.Done,
                contentDescription = null,
                modifier = Modifier.size(16.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
        }
        Text(if (saved) "تم الحفظ" else text)
    }
}

/** سطر يعرض القيمة المخزّنة فعلاً على الجهاز — يُحدَّث فور كل حفظ */
@Composable
private fun SavedLine(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.primary
    )
}

private fun themeLabel(mode: Int): String = when (mode) {
    AppPrefs.THEME_LIGHT -> "فاتح"
    AppPrefs.THEME_DARK -> "داكن"
    else -> "النظام"
}

@Composable
private fun SectionCard(
    title: String,
    hint: String? = null,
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
            hint?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            content()
        }
    }
}
