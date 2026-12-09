package com.videodownloader.app.util

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import java.io.File

// ═══════════════════════════════════════════════════════════════
// مثبّت التحديث — فتح مثبّت النظام على ملف الـ APK المنزّل
// داخل ذاكرة التطبيق المؤقتة عبر FileProvider
// ═══════════════════════════════════════════════════════════════

object AppUpdater {

    /** فتح نافذة تثبيت النظام للملف — يرمي استثناءً برسالة عربية عند الفشل */
    fun install(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context, context.packageName + ".fileprovider", apkFile
        )
        val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            // بعض الأجهزة لا تعرف ACTION_INSTALL_PACKAGE — نجرّب ACTION_VIEW
            try {
                val view = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(view)
            } catch (e: Exception) {
                throw Exception("تعذر فتح مثبّت النظام — ${e.message ?: "أعد المحاولة"}")
            }
        } catch (e: Exception) {
            throw Exception("تعذر فتح مثبّت النظام — ${e.message ?: "أعد المحاولة"}")
        }
    }
}
