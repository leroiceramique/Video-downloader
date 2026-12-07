package com.videodownloader.app.util

import java.util.Locale

// ═══════════════════════════════════════════════════════════════
// أدوات تنسيق عربية للأحجام والمدد الزمنية
// ═══════════════════════════════════════════════════════════════

fun formatBytes(bytes: Long?): String {
    if (bytes == null || bytes <= 0) return "—"
    val mb = bytes / (1024.0 * 1024.0)
    return when {
        mb >= 1024 -> String.format(Locale.US, "%.2f غ.ب", mb / 1024)
        mb >= 1 -> String.format(Locale.US, "%.1f م.ب", mb)
        else -> String.format(Locale.US, "%.0f ك.ب", bytes / 1024.0)
    }
}

fun formatDuration(sec: Long?): String {
    if (sec == null || sec <= 0) return "—"
    val h = sec / 3600
    val m = (sec % 3600) / 60
    val s = sec % 60
    return if (h > 0) {
        String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    } else {
        String.format(Locale.US, "%d:%02d", m, s)
    }
}

/** تنظيف اسم الملف من المحارف غير الآمنة قبل حفظه */
fun sanitizeFileName(name: String): String =
    name.replace(Regex("[\\\\/:*?\"<>|]"), "_").take(80).ifBlank { "download" }
