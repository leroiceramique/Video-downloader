package com.videodownloader.app.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.UpdatePhase

// ═══════════════════════════════════════════════════════════════
// نافذة التحديث اليدوي — واجهة تحديث كاملة داخل التطبيق:
//   إشعار بالتحديث ← تنزيل بنسبة تقدم ← فتح مثبّت النظام للتثبيت
// بلا خروج من التطبيق ولا إعادة تنزيل التطبيق من جديد
// ═══════════════════════════════════════════════════════════════

@Composable
fun UpdateDialog(vm: MainViewModel, onDismiss: () -> Unit) {
    val phaseOrNull by vm.update.collectAsState()
    val phase = phaseOrNull ?: return
    val context = LocalContext.current

    AlertDialog(
        onDismissRequest = {
            // أثناء التنزيل نغلق فقط — التنزيل مستمر وشريط التحديث
            // في الرئيسية يظل ظاهراً لإكمال العملية
            onDismiss()
        },
        title = {
            Text(
                text = when (phase) {
                    is UpdatePhase.Available -> "تحديث جديد v${phase.info.versionName}"
                    is UpdatePhase.Downloading -> "جارٍ تنزيل التحديث ${phase.percent}٪"
                    is UpdatePhase.Ready -> "جاهز للتثبيت v${phase.info.versionName}"
                    UpdatePhase.UpToDate -> "التطبيق محدّث"
                    is UpdatePhase.Failed -> "تعذر التحديث"
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (phase) {
                    is UpdatePhase.Available -> {
                        if (phase.info.notes.isNotBlank()) {
                            Text(
                                text = phase.info.notes,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 8,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = "سيتم تنزيل الإصدار الجديد وتثبيته مباشرة — " +
                                "بلا حاجة لإعادة تحميل التطبيق من جديد",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    is UpdatePhase.Downloading -> {
                        LinearProgressIndicator(
                            progress = { phase.percent / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "لا تغلق التطبيق حتى يكتمل التنزيل",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    is UpdatePhase.Ready -> {
                        Text(
                            text = "تم التنزيل بنجاح — اضغط «تثبيت الآن» ووافق على " +
                                "التثبيت من هذا المصدر إذا طلب النظام ذلك",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "بياناتك وسجل التحميلات لن تتأثر بالتحديث",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    UpdatePhase.UpToDate -> {
                        Text(
                            text = "أنت تستخدم أحدث إصدار متاح حالياً",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }

                    is UpdatePhase.Failed -> {
                        Text(
                            text = phase.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            when (phase) {
                is UpdatePhase.Available -> Button(onClick = { vm.downloadUpdate() }) {
                    Text("تحديث الآن")
                }
                is UpdatePhase.Downloading -> Button(onClick = { vm.cancelUpdateDownload() }) {
                    Text("إلغاء التنزيل")
                }
                is UpdatePhase.Ready -> Button(onClick = {
                    vm.installUpdate(context)
                }) { Text("تثبيت الآن") }
                UpdatePhase.UpToDate -> Button(onClick = {
                    vm.dismissUpdate()
                    onDismiss()
                }) { Text("تم") }
                is UpdatePhase.Failed -> Button(onClick = { vm.retryUpdate() }) {
                    Text("إعادة المحاولة")
                }
            }
        },
        dismissButton = {
            when (phase) {
                is UpdatePhase.Available ->
                    TextButton(onClick = onDismiss) { Text("لاحقاً") }
                is UpdatePhase.Ready ->
                    TextButton(onClick = onDismiss) { Text("لاحقاً") }
                else -> {}
            }
        }
    )
}
