package com.videodownloader.app.ui.components

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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

// ═══════════════════════════════════════════════════════
// نافذة «مشاهدة إعلان» — تمنح محاولة تحميل إضافية بعد الإتمام
//
// ‹عرض الإعلانات الحقيقية›:
//   إذا لصق المالك كود وحدته الإعلانية (Adsterra / PropellerAds أو أي
//   شبكة ويب) من الإعدادات المخفية، يُعرض داخل WebView هنا فعلياً —
//   وسم <script> أو <iframe> يُغلّف بصفحة HTML، أو رابط مباشر
//   (Adsterra Smart Direct) يُحمّل كصفحة كاملة.
//
// ‹منح المكافأة›:
//   شبكات الويب لا توفّر إشعار إتمام موثوقاً داخل التطبيق، لذا
//   المؤقت (15 ثانية) هو شرط الإكمال — يُفعّل زر «احصل على محاولتك»
//   بعد انتهائه أثناء ظهور الإعلان.
//
// ‹قبل ربط المالك كوداً›:
//   تظهر مساحة إعلان محايدة مع العدّاد — النظام يعمل والإعلان
//   الحقيقي يُفعّل فور لصق الكود من الإعدادات (للمالك فقط).
// ═══════════════════════════════════════════════════════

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
    adCode: String,
    durationSec: Int,
    busy: Boolean,
    onComplete: () -> Unit,
    onDismiss: () -> Unit
) {
    var seconds by remember { mutableIntStateOf(durationSec) }

    LaunchedEffect(Unit) {
        while (seconds > 0) {
            delay(1000)
            seconds -= 1
        }
    }

    val done = seconds <= 0
    val code = adCode.trim()
    val hasRealAd = code.isNotEmpty()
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

                // ─── المساحة الإعلانية: WebView بكود الشبكة الحقيقي، أو مساحة محايدة ───
                if (hasRealAd) {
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
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(150.dp)
                            .background(
                                MaterialTheme.colorScheme.surfaceVariant,
                                RoundedCornerShape(12.dp)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator(
                                progress = { seconds.toFloat() / durationSec },
                                modifier = Modifier.size(56.dp),
                                strokeWidth = 5.dp
                            )
                            Text(
                                text = if (done) "اكتملت المشاهدة" else "$seconds ثانية",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                    }
                }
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
