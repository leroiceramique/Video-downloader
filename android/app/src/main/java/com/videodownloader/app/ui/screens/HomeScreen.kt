package com.videodownloader.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlternateEmail
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.videodownloader.app.data.VideoFormat
import com.videodownloader.app.data.VideoInfo
import com.videodownloader.app.ui.AnalyzeState
import com.videodownloader.app.ui.JobPhase
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.components.AdCountdownDialog
import com.videodownloader.app.ui.theme.BrandGradient
import com.videodownloader.app.ui.theme.SuccessGreen
import com.videodownloader.app.ui.theme.WarnAmber
import com.videodownloader.app.util.formatBytes
import com.videodownloader.app.util.formatDuration

// ═══════════════════════════════════════════════════════════
// الشاشة الرئيسية — رابط ← تحليل ← جودات ← تحميل ← متابعة ← حفظ
// هوية بصرية: تدرّج بنفسجي/وردي، بطاقات ناعمة، شارات فوق الصورة
// لا توجد بوابة مالك داخل التطبيق — الإعدادات الإدارية على الخادم
// بمصادقة Bearer عبر /api/admin/ads-config، ومزوّد الإعلانات
// يحدده الخادم حصراً (startio/webview/admob/disabled)
// ═══════════════════════════════════════════════════════════

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

@Composable
fun HomeScreen(vm: MainViewModel) {
    val context = LocalContext.current
    val analyzeState by vm.analyze.collectAsState()
    val job by vm.job.collectAsState()
    val quota by vm.quota.collectAsState()
    val selectedFormat by vm.selectedFormat.collectAsState()
    val snack by vm.snack.collectAsState()
    val cleanedUrl by vm.cleanedUrl.collectAsState()
    val urlInput = remember { mutableStateOf("") }

    val snackbarHostState = remember { SnackbarHostState() }

    // مزامنة حقل الإدخال مع الرابط المنظّف (استخراج من نص ملصوق)
    LaunchedEffect(cleanedUrl) {
        cleanedUrl?.let {
            urlInput.value = it
            vm.consumeCleanedUrl()
        }
    }

    // إعادة تهيئة الواجهة بعد تحميل ناجح — حقل فارغ لرابط جديد
    LaunchedEffect(job) {
        if (job is JobPhase.Done) {
            urlInput.value = ""
            vm.resetForNewDownload()
        }
    }

    var showAdDialog by remember { mutableStateOf(false) }
    var adBusy by remember { mutableStateOf(false) }
    var adAttempt by remember { mutableIntStateOf(0) }

    // طلب إذن الإشعارات (Android 13+) لإشعارات نظام التحميل
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    // ─── عند needAd: المزوّد يحدده الخادم — لا مكافأة بلا إعلان ───
    // admob/startio يعرضان إعلاناً أصلياً مباشرة (المكافأة خادمية عبر
    // SSV أو جلسة بساعة الخادم)؛ webview يفتح نافذة العدّاد بالكود
    // الخادمي؛ أي فشل = رسالة «تعذّر تحميل الإعلان حالياً» مع زر
    // تحديث — بلا عدّاد محايد وبلا مكافأة مجانية أبداً.
    LaunchedEffect(job is JobPhase.NeedAd, adAttempt) {
        if (job !is JobPhase.NeedAd) {
            showAdDialog = false
            return@LaunchedEffect
        }

        // الفاصل الزمني: حقيقة الخادم (UTC) — لا عدّاد محلي
        val waitSec = vm.secondsUntilNextAd()
        if (waitSec > 0) {
            vm.notifyAdInterval(waitSec)
            showAdDialog = false
            return@LaunchedEffect
        }

        vm.onNeedAd(context.findActivity()) { showAdDialog = true }
    }

    LaunchedEffect(snack) {
        snack?.let { message ->
            snackbarHostState.showSnackbar(message)
            vm.consumeSnack()
        }
    }

    Scaffold(
        containerColor = Color.Transparent,
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ─── الترويسة ───
            BrandHeader()

            PlatformStrip()

            QuotaBanner(quota?.totalAttempts)

            val failed = analyzeState as? AnalyzeState.Failed
            val ready = analyzeState as? AnalyzeState.Ready

            // ─── حقل الرابط + زر اللصق + زر التحليل ───
            UrlSection(
                urlInput = urlInput,
                loading = analyzeState is AnalyzeState.Loading,
                onAnalyze = { vm.analyze(urlInput.value) },
                onPasteAndAnalyze = { text ->
                    urlInput.value = text
                    vm.analyze(text)
                }
            )

            // ─── رسالة خطأ التحليل ───
            if (failed != null) {
                ErrorCard(failed.message)
            }

            // ─── بطاقة النتيجة والجودات ───
            if (ready != null) {
                MediaCard(vm, ready.info, ready.demo)

                Text(
                    text = "اختر الجودة",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onBackground
                )
                val videos = ready.info.formats.filter { it.kind == "video" }
                val audios = ready.info.formats.filter { it.kind == "audio" }
                if (videos.isNotEmpty()) {
                    FormatList(videos, selectedFormat) { vm.selectFormat(it) }
                } else {
                    Text(
                        text = "لا توجد جودات فيديو لهذا الرابط — يمكنك تحميل الصوت MP3 أدناه",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (audios.isNotEmpty()) {
                    Text(
                        text = "الصوت MP3",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FormatList(audios, selectedFormat) { vm.selectFormat(it) }
                }

                // ─── زر البدء ───
                // تيك توك: الزر الأساسي «بدون علامة مائية» عبر مسار tikwm
                // السريع على الخادم، مع خيار التحميل العادي تحته
                val isTikTokLink = vm.isCurrentLinkTikTok()
                val startEnabled = selectedFormat != null &&
                    (job is JobPhase.None || job is JobPhase.Done || job is JobPhase.Failed)
                if (isTikTokLink) {
                    GradientButton(
                        text = "تحميل بدون علامة مائية",
                        icon = Icons.Filled.Download,
                        enabled = startEnabled,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 33) {
                                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            vm.startDownload(nowm = true)
                        }
                    )
                    TextButton(
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 33) {
                                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            vm.startDownload(nowm = false)
                        },
                        enabled = startEnabled,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("تحميل عادي (بشعار المنصة)") }
                } else {
                    GradientButton(
                        text = "ابدأ التحميل",
                        icon = Icons.Filled.Download,
                        enabled = startEnabled,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            if (Build.VERSION.SDK_INT >= 33) {
                                notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            vm.startDownload()
                        }
                    )
                }
            }

            // ─── بطاقة المهمة الجارية ───
            JobCard(
                phase = job,
                onCancel = { vm.cancelJob() },
                onDismiss = { vm.dismissJob() },
                onWatchAd = { adAttempt++ }
            )
        }
    }

    // ─── نافذة الإعلان — الجلسة والكود من الخادم حصراً ───
    // تعرض بديل الويب (provider=webview) أو رسالة عدم التوفر مع زر
    // التحديث؛ لا تظهر أبداً عدّاداً يمنح مكافأة بلا إعلان.
    if (showAdDialog && job is JobPhase.NeedAd) {
        val webSession by vm.webAdSession.collectAsState()
        val webConfig by vm.webAdConfig.collectAsState()
        AdCountdownDialog(
            noAdAvailable = webSession?.ok != true,
            adCode = webSession?.code ?: webConfig?.code.orEmpty(),
            durationSec = webSession?.durationSec ?: 15,
            busy = adBusy,
            onComplete = {
                adBusy = true
                vm.onWebAdCompleted()
            },
            onDismiss = {
                showAdDialog = false
                vm.dismissAd()
            },
            onRetry = {
                // إعادة تدفق كامل حسب المزوّد — جلسة جديدة بساعة الخادم
                showAdDialog = false
                adBusy = false
                adAttempt++
            }
        )
    }
}

// ═══════════════════════════ مكونات الواجهة ═══════════════════════════

/** ترويسة التطبيق: شعار متدرّج + عنوان + وصف */
@Composable
private fun BrandHeader() {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(15.dp))
                .background(Brush.linearGradient(BrandGradient)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Download,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp)
            )
        }
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = "محمّل الفيديو والصوت",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground
            )
            Text(
                text = "من يوتيوب وتيك توك وإنستغرام — فيديو بأي جودة أو صوت MP3",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

/** شريط المنصات المدعومة */
@Composable
private fun PlatformStrip() {
    val items = listOf(
        Icons.Filled.SmartDisplay to "YouTube",
        Icons.Filled.MusicNote to "TikTok",
        Icons.Filled.PhotoCamera to "إنستغرام",
        Icons.Filled.AlternateEmail to "X / تويتر",
        Icons.Filled.ThumbUp to "فيسبوك",
        Icons.Filled.Headphones to "ساوند كلاود",
        Icons.Filled.Language to "وأكثر"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        items.forEach { (icon, label) ->
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(50))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .border(
                        1.dp,
                        MaterialTheme.colorScheme.outlineVariant,
                        RoundedCornerShape(50)
                    )
                    .padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(15.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** شريط المحاولات المجانية */
@Composable
private fun QuotaBanner(totalAttempts: Int?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                Icons.Filled.Bolt,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = when {
                    totalAttempts == null -> "جاري جلب حالة المحاولات…"
                    totalAttempts > 0 -> "المحاولات المتاحة: $totalAttempts"
                    else -> "لا توجد محاولات — شاهد إعلاناً للحصول على محاولة"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "مجانية كل 24 ساعة",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.65f)
            )
        }
    }
}

/** حقل الرابط مع لصق سريع + زر تحليل متدرّج */
@Composable
private fun UrlSection(
    urlInput: MutableState<String>,
    loading: Boolean,
    onAnalyze: () -> Unit,
    onPasteAndAnalyze: (String) -> Unit
) {
    val context = LocalContext.current
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        OutlinedTextField(
            value = urlInput.value,
            onValueChange = { urlInput.value = it },
            modifier = Modifier.fillMaxWidth(),
            placeholder = {
                Text("الصق رابط الفيديو هنا", color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            leadingIcon = {
                Icon(
                    Icons.Filled.Link,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            trailingIcon = {
                IconButton(onClick = {
                    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                    if (text.isNotBlank()) onPasteAndAnalyze(text)
                }) {
                    Icon(
                        Icons.Filled.ContentPaste,
                        contentDescription = "لصق",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.medium
        )
        GradientButton(
            text = if (loading) "جاري التحليل…" else "تحليل الرابط",
            icon = Icons.Filled.Search,
            enabled = !loading && urlInput.value.isNotBlank(),
            loading = loading,
            modifier = Modifier.fillMaxWidth(),
            onClick = onAnalyze
        )
    }
}

/** بطاقة الفيديو: صورة مصغّرة بتدرّج + شارات + العنوان والناشر */
@Composable
private fun MediaCard(vm: MainViewModel, info: VideoInfo, demo: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(190.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                AsyncImage(
                    model = vm.absoluteUrl(info.thumbnail),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                // تظليل سفلي لقراءة الشارات فوق الصورة
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color.Transparent,
                                0.55f to Color.Transparent,
                                1f to Color.Black.copy(alpha = 0.55f)
                            )
                        )
                )
                if (demo) {
                    Text(
                        text = "وضع التطوير",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
                if (info.isLive || info.durationSec != null) {
                    Text(
                        text = if (info.isLive) "بث مباشر" else formatDuration(info.durationSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(10.dp)
                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp)
                    )
                }
            }
            Column(
                Modifier.padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val uploader = info.uploader
                if (!uploader.isNullOrBlank() || info.platform.isNotBlank()) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!uploader.isNullOrBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    Icons.Filled.Person,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = uploader,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        if (info.platform.isNotBlank()) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(
                                    Icons.Filled.SmartDisplay,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(14.dp)
                                )
                                Text(
                                    text = info.platform,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** بطاقات اختيار الجودة — حالة مختارة بحدود بلون الهوية */
@Composable
private fun FormatList(
    formats: List<VideoFormat>,
    selected: VideoFormat?,
    onSelect: (VideoFormat) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        formats.forEach { format ->
            val isSelected = format == selected
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        if (isSelected) {
                            MaterialTheme.colorScheme.primaryContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainer
                        }
                    )
                    .border(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        },
                        shape = RoundedCornerShape(14.dp)
                    )
                    .clickable { onSelect(format) }
                    .padding(horizontal = 14.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(
                            if (isSelected) {
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                            } else {
                                MaterialTheme.colorScheme.surfaceVariant
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        if (format.kind == "video") Icons.Filled.VideoLibrary else Icons.Filled.Headphones,
                        contentDescription = null,
                        tint = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(18.dp)
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(1.dp)
                ) {
                    Text(format.label, style = MaterialTheme.typography.titleSmall)
                    Text(
                        text = "${format.ext.uppercase()} · ${formatBytes(format.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    if (isSelected) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                    contentDescription = null,
                    tint = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    },
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

/** زر بتدرّج الهوية — للتحليل وبدء التحميل والإعلان */
@Composable
private fun GradientButton(
    text: String,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    modifier: Modifier = Modifier,
    gradient: List<Color> = BrandGradient,
    compact: Boolean = false,
    onClick: () -> Unit
) {
    val shape = RoundedCornerShape(if (compact) 12.dp else 16.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .background(Brush.horizontalGradient(gradient))
            .alpha(if (enabled) 1f else 0.45f)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(
                vertical = if (compact) 9.dp else 15.dp,
                horizontal = if (compact) 18.dp else 0.dp
            ),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (loading) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = Color.White
                )
            } else if (icon != null) {
                Icon(
                    icon,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(if (compact) 16.dp else 20.dp)
                )
            }
            Text(
                text = text,
                color = Color.White,
                style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium
            )
        }
    }
}

/** شريط تقدم بتدرّج الهوية — يتقدّم من جهة البداية (يمين في RTL) */
@Composable
private fun ProgressBar(fraction: Float) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(8.dp)
            .clip(RoundedCornerShape(50))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .fillMaxHeight()
                .clip(RoundedCornerShape(50))
                .background(Brush.horizontalGradient(BrandGradient))
        )
    }
}

/** بطاقة حالة المهمة — لون وحدود حسب المرحلة */
@Composable
private fun StatusPanel(
    tint: Color,
    container: Color,
    content: @Composable ColumnScope.() -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = container),
        border = BorderStroke(1.dp, tint.copy(alpha = 0.45f))
    ) {
        Column(
            Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content
        )
    }
}

// ═══════════════════════════ بطاقات المهمة ═══════════════════════════

@Composable
private fun JobCard(
    phase: JobPhase,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onWatchAd: () -> Unit
) {
    when (phase) {
        JobPhase.None -> return

        is JobPhase.Queued -> StatusPanel(
            tint = MaterialTheme.colorScheme.tertiary,
            container = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.08f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Filled.Schedule,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.size(20.dp)
                )
                Text("في الطابور…", style = MaterialTheme.typography.titleMedium)
            }
            if (phase.position > 0) {
                Text(
                    text = "المركز ${phase.position} — انتظر دورك",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onCancel) { Text("إلغاء") }
        }

        is JobPhase.Downloading -> StatusPanel(
            tint = MaterialTheme.colorScheme.primary,
            container = MaterialTheme.colorScheme.surface
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    Icons.Filled.CloudDownload,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Text("جاري التحميل", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.weight(1f))
                Text(
                    text = "${phase.progress}%",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            ProgressBar(phase.progress / 100f)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (!phase.speedText.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Filled.Bolt,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = phase.speedText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                if (!phase.etaText.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Icon(
                            Icons.Filled.Schedule,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = "الوقت المتبقي ${phase.etaText}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onCancel) {
                    Icon(Icons.Filled.Close, contentDescription = "إلغاء")
                }
            }
        }

        is JobPhase.Saving -> StatusPanel(
            tint = MaterialTheme.colorScheme.primary,
            container = MaterialTheme.colorScheme.surface
        ) {
            Text(
                if (phase.percent > 0) "جاري حفظ الملف على الجهاز… ${phase.percent}%"
                else "جاري حفظ الملف على الجهاز…",
                style = MaterialTheme.typography.titleMedium
            )
            ProgressBar(phase.percent / 100f)
        }

        is JobPhase.Done -> StatusPanel(
            tint = SuccessGreen,
            container = SuccessGreen.copy(alpha = 0.10f)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = SuccessGreen,
                    modifier = Modifier.size(26.dp)
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("اكتمل التحميل", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "حُفظ الملف في مجلد التنزيلات/VideoDownloader",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("تم") }
            }
        }

        is JobPhase.NeedAd -> StatusPanel(
            tint = WarnAmber,
            container = WarnAmber.copy(alpha = 0.10f)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.PlayCircle,
                        contentDescription = null,
                        tint = WarnAmber,
                        modifier = Modifier.size(22.dp)
                    )
                    Text("نفدت محاولاتك المجانية", style = MaterialTheme.typography.titleMedium)
                }
                Text(
                    text = "شاهد إعلاناً قصيراً (15 ثانية) لتحصل على محاولة إضافية فوراً",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GradientButton(
                        text = "مشاهدة إعلان",
                        icon = Icons.Filled.PlayCircle,
                        compact = true,
                        gradient = listOf(Color(0xFFF59E0B), Color(0xFFF97316)),
                        onClick = onWatchAd
                    )
                    TextButton(onClick = onDismiss) { Text("لاحقاً") }
                }
            }
        }

        is JobPhase.Failed -> StatusPanel(
            tint = MaterialTheme.colorScheme.error,
            container = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        Icons.Filled.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = phase.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    StatusPanel(
        tint = MaterialTheme.colorScheme.error,
        container = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.45f)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                Icons.Filled.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = message,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium
            )
        }
    }
}
