package com.videodownloader.app.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.videodownloader.app.data.local.HistoryItem
import com.videodownloader.app.data.prefs.AppPrefs
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.theme.SuccessGreen
import com.videodownloader.app.ui.theme.WarnAmber
import com.videodownloader.app.util.formatBytes
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// ═══════════════════════════════════════════════════════════════
// شاشة سجل التحميلات — محفوظ محلياً على الجهاز (Room)
// ═══════════════════════════════════════════════════════════════

@Composable
fun HistoryScreen(vm: MainViewModel) {
    val items by vm.history.collectAsState(initial = emptyList())
    val context = LocalContext.current
    var confirmClear by remember { mutableStateOf(false) }
    val themeMode by vm.themeMode.collectAsState()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "سجل التحميلات",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f)
            )
            if (items.isNotEmpty()) {
                TextButton(onClick = { confirmClear = true }) {
                    Icon(Icons.Filled.DeleteSweep, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("مسح الكل")
                }
            }
        }

        // ─── مظهر التطبيق — التفضيل الوحيد المتبقي داخل التطبيق ───
        // (لا توجد أي إعدادات تحكم — قرار التوزيع: الإعدادات عبر الويب)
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

        if (items.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 80.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "لا توجد تحميلات بعد\nابدأ بتحليل رابط من الشاشة الرئيسية",
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items, key = { it.rowId }) { item ->
                    HistoryRow(
                        item = item,
                        onOpen = { openSavedFile(context, item) },
                        onDelete = { vm.deleteHistory(item) }
                    )
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("مسح السجل") },
            text = { Text("سيُحذف سجل التحميلات بالكامل. الملفات المحفوظة في مجلد التنزيلات لن تُمس.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.clearHistory()
                    confirmClear = false
                }) { Text("مسح") }
            },
            dismissButton = {
                TextButton(onClick = { confirmClear = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun HistoryRow(
    item: HistoryItem,
    onOpen: () -> Unit,
    onDelete: () -> Unit
) {
    val dateText = remember(item.createdAt) {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(item.createdAt))
    }
    val isAudio = item.formatLabel.startsWith("MP3")

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (isAudio) Icons.Filled.Audiotrack else Icons.Filled.Movie,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = buildString {
                        append(item.formatLabel)
                        append(" • ")
                        append(dateText)
                        append(" • ")
                        append(formatBytes(item.sizeBytes))
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                val (statusText, statusColor) = when (item.status) {
                    "completed" -> "مكتمل" to SuccessGreen
                    "saving" -> "جاري الحفظ" to WarnAmber
                    else -> "فشل" to MaterialTheme.colorScheme.error
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor
                )
            }
            if (item.status == "completed" && item.fileUri != null) {
                IconButton(onClick = onOpen) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = "تشغيل")
                }
            }
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.Delete, contentDescription = "حذف", tint = MaterialTheme.colorScheme.error)
            }
        }
    }
}

/** فتح الملف المحفوظ بمشغّل النظام */
private fun openSavedFile(context: Context, item: HistoryItem) {
    val uri = item.fileUri ?: return
    val mime = if (item.formatLabel.startsWith("MP3")) "audio/mpeg" else "video/mp4"
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(Uri.parse(uri), mime)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching { context.startActivity(intent) }
        .onFailure {
            Toast.makeText(
                context, "تعذر فتح الملف — قد يكون محذوفاً من مجلد التنزيلات",
                Toast.LENGTH_SHORT
            ).show()
        }
}
