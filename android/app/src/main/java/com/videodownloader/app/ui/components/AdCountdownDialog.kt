package com.videodownloader.app.ui.components

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.delay

// ═════════════════════════════════════════════════════
// نافذة «مشاهدة إعلان» — البديل الويب من الخادم فقط
//
// إشعار الإصلاح #4: العدّاد المحايد الفارغ أُلغي نهائياً —
// لا يوجد أي مسار يمنح محاولة إضافية بدون إعلان:
//   • بدون إعلان مُعد على الخادم → رسالة «لا يوجد إعلان متاح حالياً،
//     حاول بعد قليل» مع زر تحديث — بلا عدّاد وبلا زر مكافأة.
//   • مع إعلان ويب مُعد (Adsterra / PropellerAds) → الكود والمدة
//     يأتيان من الخادم (جلسة POST /api/ads/session) والمنح لا يحدث
//     إلا بعد اجتياز التحقق الزمني بساعة الخادم.
// مكافأة AdMob الحقيقية لا تمر هنا إطلاقاً — تُمنح خادمياً عبر SSV.
// ═════════════════════════════════════════════════════

/** تغليف كود الشبكة في صفحة HTML جاهزة للـ WebView (null إن كان رابطاً مباشراً) */
private fun adDocument(code: String): String? {
    val c = code.trim()
    if (c.isEmpty()) return null
    if (c.startsWith("http://") || c.startsWith("https://")) return null
    return """
<!DOCTYPE html><html><head><meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1"/>
<style>
  html,body{margin:0;padding:0;height:100%;overflow:hidden;background:transparent}
  body{display:flex;align-items:center;justify-content:center}
</style></head><body>$c</body></html>
""".trimIndent()
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AdCountdownDialog(
    /** false = الخادم أعلن عدم توفر إعلان أو فشل تجهيز الجلسة — لا منح نهائياً */
    noAdAvailable: Boolean,
    adCode: String,
    /** مدة العدّاد — من جلسة الخادم (ساعة الخادم هي المرجع) */
    durationSec: Int,
    busy: Boolean,
    /** true = جاري تحميل إعلان SDK بحضور المستخدم قبل عرضه أو إعلان عدم التوفر */
    preparing: Boolean = false,
    /** سبب عدم التوفر القادم من طبقة الإعلانات — للتشخيص داخل الرسالة */
    errorMsg: String? = null,
    onComplete: () -> Unit,
    onDismiss: () -> Unit,
    onRetry: () -> Unit
) {
    if (preparing) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = {
                Text(
                    text = "جاري تحضير الإعلان…",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.5.dp
                    )
                    Text(
                        text = "نتصل بشبكة الإعلانات ونجهّز إعلاناً لك — لحظات…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = onDismiss) { Text("لاحقاً") }
            }
        )
        return
    }

    if (noAdAvailable) {
        AlertDialog(
            onDismissRequest = { if (!busy) onDismiss() },
            title = {
                Text(
                    text = "لا يوجد إعلان متاح",
                    style = MaterialTheme.typography.titleLarge
                )
            },
            text = {
                Text(
                    text = errorMsg?.takeIf { it.isNotBlank() }
                        ?: "لا يوجد إعلان متاح حالياً، حاول بعد قليل — " +
                        "أو تحقق من الاتصال بالخادم ثم حدّث.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                TextButton(onClick = onRetry, enabled = !busy) { Text("تحديث") }
            },
            dismissButton = {
                TextButton(onClick = onDismiss, enabled = !busy) { Text("لاحقاً") }
            }
        )
        return
    }

    var seconds by remember { mutableIntStateOf(durationSec) }

    LaunchedEffect(Unit) {
        while (seconds > 0) {
            delay(1000)
            seconds -= 1
        }
    }

    val done = seconds <= 0
    val code = adCode.trim()
    val htmlDoc = remember(code) { adDocument(code) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = {
            Text(
                text = "مشاهدة إعلان",
                style = MaterialTheme.typography.titleLarge
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "أكمل مشاهدة الإعلان لتحصل على محاولة تحميل إضافية فوراً",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                // ─── المساحة الإعلانية: كود الشبكة من الخادم داخل WebView ───
                AndroidView(
                    factory = { ctx ->
                        WebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.mediaPlaybackRequiresUserGesture = false
                            setBackgroundColor(android.graphics.Color.TRANSPARENT)
                            val doc = htmlDoc
                            if (doc != null) {
                                loadDataWithBaseURL(
                                    "https://vdownloader.local/", doc,
                                    "text/html", "utf-8", null
                                )
                            } else {
                                loadUrl(code)
                            }
                        }
                    },
                    onRelease = { it.stopLoading(); it.destroy() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(240.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = onComplete,
                enabled = done && !busy
            ) {
                Text(
                    when {
                        busy -> "جاري التحقق"
                        done -> "احصل على محاولتك"
                        else -> "انتظر $seconds ثانية"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !busy) {
                Text("لاحقاً")
            }
        }
    )
}
