package com.videodownloader.app.util

// ═══════════════════════════════════════════════════════
// استخراج الرابط من أي نص ملصوق — يصلح مشكلة «رابط غير صالح»
//
// زر «نسخ الرابط» في تطبيقات المشاركة غالباً ينسخ نصاً كاملاً
// وليس الرابط وحده، مثل:
//   "شاهد هذا الفيديو! https://vm.tiktok.com/ZMxxx/ 🔥🔥"
//   "Check out this reel https://www.instagram.com/reel/ABC/ #reels"
//   "محمّل الفيديو: vm.tiktok.com/ZMxxx"
// الدالة تنتزع أول رابط http(s) من النص، وتقبل الروابط بلا
// بروتوكول (www.)، وتنظّف المحارف غير المرئية وعلامات الترقيم.
// ═══════════════════════════════════════════════════════

private val INVISIBLE_CHARS = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2066-\\u2069\\uFEFF\\u00AD]")
private val URL_IN_TEXT = Regex("https?://[^\\s<>\"'`]+", RegexOption.IGNORE_CASE)
private val BARE_HOST = Regex("^(www\\.)?[\\w-]+(\\.[\\w-]{2,})+", RegexOption.IGNORE_CASE)

fun extractUrl(raw: String): String {
    val cleaned = raw.replace(INVISIBLE_CHARS, "").trim()
    val found = URL_IN_TEXT.find(cleaned)?.value ?: cleaned
    var url = found
    if (!url.startsWith("http", ignoreCase = true) && BARE_HOST.containsMatchIn(url)) {
        url = "https://$url"
    }
    // علامات ترقيم لاصقة في نهاية الرابط من اقتباس النص
    url = url.trimEnd(')', ']', '}', '>', ',', ';', ':', '.', '!', '?', '\'', '"', '»', '…')
    return url.trim()
}
