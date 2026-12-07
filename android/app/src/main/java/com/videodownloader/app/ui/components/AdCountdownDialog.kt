package com.videodownloader.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

// ═══════════════════════════════════════════════════════════════
// نافذة الإعلان الاحتياطية — عدّاد 15 ثانية (نفس سلوك الويب)
// تُعرض عندما لا يتوفر إعلان AdMob جاهز (أو قبل ربط الحساب).
//
// نقطة الربط لشبكات Adsterra / PropellerAds:
// استبدل صندوق «المساحة الإعلانية» أدناه بـ WebView يحمّل وحدة
// إعلانك، وامنح المكافأة فقط بعد إتمام الإعلان في الـ WebView.
// ═══════════════════════════════════════════════════════════════

@Composable
fun AdCountdownDialog(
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

                // ─── المساحة الإعلانية (نقطة الربط للشبكات الحقيقية) ───
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(150.dp)
                        .background(
                            MaterialTheme.colorScheme.surfaceVariant,
                            RoundedCornerShape(12.dp)
                        )
                        .padding(16.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (done) {
                            Text(
                                text = "اكتمل العدّاد",
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.primary
                            )
                        } else {
                            CircularProgressIndicator(
                                progress = { seconds.toFloat() / durationSec },
                                modifier = Modifier.size(56.dp),
                                strokeWidth = 5.dp
                            )
                            Text(
                                text = "$seconds ثانية",
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        Text(
                            text = "مساحة إعلانية — سيظهر هنا إعلان Adsterra أو PropellerAds بعد ربط مفاتيح حسابك",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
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
