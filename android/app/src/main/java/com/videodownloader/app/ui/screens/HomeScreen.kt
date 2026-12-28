package com.videodownloader.app.ui.screens

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.videodownloader.app.DownloaderApp
import com.videodownloader.app.data.VideoFormat
import com.videodownloader.app.ui.JobPhase
import com.videodownloader.app.ui.MainViewModel
import com.videodownloader.app.ui.components.AdCountdownDialog
import com.videodownloader.app.ui.theme.SuccessGreen
import com.videodownloader.app.ui.theme.WarnAmber
import com.videodownloader.app.util.formatBytes
import com.videodownloader.app.util.formatDuration

// ═══════════════════════════════════════════════════════
// الشاشة الرئيسية: رابط ← تحليل ← جودات ← تحميل ← متابعة ← حفظ
// الإعدادات للمالك فقط: 7 نقرات متتالية على العنوان ثم إدخال رمز PIN
// ═══════════════════════════════════════════════════════

private const val SECRET_TAPS = 7
private const val SECRET_TAP_WINDOW_MS = 2500L

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** نقرات بدون تموّج مرئي — للإيماءة السرية */
private fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier =
    this.then(
        Modifier.clickable(
            interactionSource = MutableInteractionSource(),
            indication = null,
            onClick = onClick
        )
    )

@Composable
fun HomeScreen(vm: MainViewModel, onOpenSettings: () -> Unit = {}) {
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
    // (بطاقة النجاح تبقى ظاهرة حتى يضغط «تم» — التصفير يشمل حقل الرابط والجودات)
    LaunchedEffect(job) {
        if (job is JobPhase.Done) {
            urlInput.value = ""
            vm.resetForNewDownload()
        }
    }

    var showAdDialog by remember { mutableStateOf(false) }
    var adBusy by remember { mutableStateOf(false) }
    var adAttempt by remember { mutableIntStateOf(0) }

    // ═══ بوابة المالك السرية: نقرات متتالية على العنوان ثم رمز PIN ═══
    var secretTaps by remember { mutableIntStateOf(0) }
    var lastTapAt by remember { mutableStateOf(0L) }
    var showPinDialog by remember { mutableStateOf(false) }
    var pinInput by remember { mutableStateOf("") }
    var pinError by remember { mutableStateOf(false) }

    // طلب إذن الإشعارات (Android 13+) لإشعارات نظام التحميل
    val notifPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    // عند needAd: جرب إعلان AdMob الجاهز وإلا افتح العدّاد الاحتياطي
    LaunchedEffect(job is JobPhase.NeedAd, adAttempt) {
        if (job !is JobPhase.NeedAd) {
            showAdDialog = false
            return@LaunchedEffect
        }
        val adManager = (context.applicationContext as DownloaderApp).adManager
        val activity = context.findActivity()
        var earned = false
        val showed = activity != null && adManager.canShowNow() &&
            adManager.tryShow(
                activity,
                onEarned = {
                    earned = true
                    vm.onAdCompleted(fromAdMob = true)
                },
                onDismissed = {
                    if (!earned) showAdDialog = true
                }
            )
        if (!showed) showAdDialog = true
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
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            // ─── العنوان (إيماءة المالك السرية: 7 نقرات متتالية) ───
            Text(
                text = if (secretTaps in 1..(SECRET_TAPS - 1)) {
                    "محمّل الفيديو والصوت (${SECRET_TAPS - secretTaps})"
                } else {
                    "محمّل الفيديو والصوت"
                },
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
                modifier = Modifier.clickableNoRipple {
                    val now = System.currentTimeMillis()
                    secretTaps = if (now - lastTapAt > SECRET_TAP_WINDOW_MS) 1 else secretTaps + 1
                    lastTapAt = now
                    if (secretTaps >= SECRET_TAPS) {
                        secretTaps = 0
                        pinInput = ""
                        pinError = false
                        showPinDialog = true
                    }
                }
            )

            QuotaBanner(quota?.totalAttempts, quota?.resetsAtMs)

            // ─── حقل الرابط + زر اللصق ───
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = urlInput.value,
                    onValueChange = { urlInput.value = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text("الصق رابط الفيديو هنا") },
                    singleLine = true,
                    shape = RoundedCornerShape(12.dp)
                )
                IconButton(
                    onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                        val text = cm?.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                        if (text.isNotBlank()) {
                            urlInput.value = text
                            vm.analyze(text)
                        }
                    },
                    modifier = Modifier.height(56.dp)
                ) {
                    Icon(Icons.Filled.ContentPaste, contentDescription = "لصق")
                }
                Button(
                    onClick = { vm.analyze(urlInput.value) },
                    enabled = analyzeState !is com.videodownloader.app.ui.AnalyzeState.Loading,
                    modifier = Modifier.height(56.dp)
                ) {
                    if (analyzeState is com.videodownloader.app.ui.AnalyzeState.Loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                    } else {
                        Icon(Icons.Filled.Search, contentDescription = null)
                        Spacer(Modifier.width(4.dp))
                        Text("تحليل")
                    }
                }
            }

            // ─── رسالة خطأ التحليل ───
            val failed = analyzeState as? com.videodownloader.app.ui.AnalyzeState.Failed
            if (failed != null) {
                ErrorCard(failed.message)
            }

            // ─── بطاقة النتيجة والجودات ───
            val ready = analyzeState as? com.videodownloader.app.ui.AnalyzeState.Ready
            if (ready != null) {
                MediaCard(vm, ready.info, ready.demo)

                Text(
                    text = "اختر الجودة",
                    style = MaterialTheme.typography.titleMedium
                )
                val videos = ready.info.formats.filter { it.kind == "video" }
                val audios = ready.info.formats.filter { it.kind == "audio" }
                if (videos.isNotEmpty()) {
                    FormatRow(videos, selectedFormat) { vm.selectFormat(it) }
                } else {
                    Text(
                        text = "لا توجد جودات فيديو لهذا الرابط — يمكنك تحميل الصوت MP3 أدناه",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (audios.isNotEmpty()) {
                    Text(
                        text = "صوت MP3",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FormatRow(audios, selectedFormat) { vm.selectFormat(it) }
                }

                Button(
                    onClick = {
                        if (Build.VERSION.SDK_INT >= 33) {
                            notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        vm.startDownload()
                    },
                    enabled = selectedFormat != null &&
                        (job is JobPhase.None || job is JobPhase.Done || job is JobPhase.Failed),
                    modifier = Modifier.fillMaxWidth().height(52.dp)
                ) {
                    Icon(Icons.Filled.Download, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text("ابدأ التحميل", style = MaterialTheme.typography.titleMedium)
                }
            }

            // ─── بطاقة المهمة الجارية ───
            JobCard(job,
                onCancel = { vm.cancelJob() },
                onDismiss = { vm.dismissJob() },
                onWatchAd = { adAttempt++ }
            )
        }
    }

    // ─── نافذة الإعلان الاحتياطية (WebView بكود الشبكة الحقيقي إن لصقه المالك) ───
    if (showAdDialog && job is JobPhase.NeedAd) {
        AdCountdownDialog(
            adCode = vm.currentAdCode(),
            durationSec = vm.adDurationSec,
            busy = adBusy,
            onComplete = {
                adBusy = true
                vm.onAdCompleted(fromAdMob = false)
            },
            onDismiss = {
                showAdDialog = false
                vm.dismissAd()
            }
        )
    }

    // ─── نافذة رمز المالك (لا تظهر إلا بعد الإيماءة السرية) ───
    if (showPinDialog) {
        AlertDialog(
            onDismissRequest = {
                showPinDialog = false
                pinError = false
            },
            title = { Text("رمز المالك") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "أدخل الرمز لفتح الإعدادات",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = pinInput,
                        onValueChange = {
                            pinInput = it
                            pinError = false
                        },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        isError = pinError,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                        placeholder = { Text("••••") },
                        supportingText = if (pinError) {
                            { Text("الرمز غير صحيح") }
                        } else null
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (vm.validateOwnerPin(pinInput)) {
                            showPinDialog = false
                            onOpenSettings()
                        } else {
                            pinError = true
                        }
                    },
                    enabled = pinInput.isNotBlank()
                ) { Text("فتح") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showPinDialog = false
                    pinError = false
                }) { Text("إلغاء") }
            }
        )
    }
}

// ═══════════ شريط الحصة ═══════════

@Composable
private fun QuotaBanner(totalAttempts: Int?, resetsAtMs: Long?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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
                text = "محاولة مجانية كل 24 ساعة",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
            )
        }
    }
}

// ═══════════ بطاقة الفيديو ═══════════

@Composable
private fun MediaCard(vm: MainViewModel, info: com.videodownloader.app.data.VideoInfo, demo: Boolean) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(180.dp)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            ) {
                AsyncImage(
                    model = vm.absoluteUrl(info.thumbnail),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (demo) {
                    Text(
                        text = "نموذج معاينة (وضع التطوير)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier
                            .padding(8.dp)
                            .background(
                                MaterialTheme.colorScheme.primary,
                                RoundedCornerShape(6.dp)
                            )
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Text(
                    text = formatDuration(info.durationSec),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(6.dp))
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = info.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!info.uploader.isNullOrBlank()) {
                    Text(
                        text = info.uploader,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

// ═══════════ صف الجودات ═══════════

@Composable
private fun FormatRow(
    formats: List<VideoFormat>,
    selected: VideoFormat?,
    onSelect: (VideoFormat) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        formats.forEach { format ->
            FilterChip(
                selected = selected == format,
                onClick = { onSelect(format) },
                label = {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(format.label, style = MaterialTheme.typography.labelLarge)
                        Text(
                            text = formatBytes(format.sizeBytes),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        }
    }
}

// ═══════════ بطاقة المهمة الجارية ═══════════

@Composable
private fun JobCard(
    phase: JobPhase,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onWatchAd: () -> Unit
) {
    when (phase) {
        is JobPhase.None -> return
        is JobPhase.Queued -> SimpleCard {
            Text("في الطابور…", style = MaterialTheme.typography.titleMedium)
            if (phase.position > 0) {
                Text(
                    text = "المركز ${phase.position} — انتظر دورك",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onCancel) { Text("إلغاء") }
        }

        is JobPhase.Downloading -> SimpleCard {
            Text(
                text = "جاري التحميل ${phase.progress}%",
                style = MaterialTheme.typography.titleMedium
            )
            LinearProgressIndicator(
                progress = { phase.progress / 100f },
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!phase.speedText.isNullOrBlank()) {
                    Text(
                        text = phase.speedText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!phase.etaText.isNullOrBlank()) {
                    Text(
                        text = "الوقت المتبقي ${phase.etaText}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onCancel) {
                    Icon(Icons.Filled.Close, contentDescription = "إلغاء")
                }
            }
        }

        is JobPhase.Saving -> SimpleCard {
            Text("جاري حفظ الملف على الجهاز…", style = MaterialTheme.typography.titleMedium)
            LinearProgressIndicator(
                progress = { phase.percent / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }

        is JobPhase.Done -> SimpleCard(borderColor = SuccessGreen) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.CheckCircle,
                    contentDescription = null,
                    tint = SuccessGreen
                )
                Spacer(Modifier.width(8.dp))
                Column {
                    Text(
                        text = "اكتمل التحميل",
                        style = MaterialTheme.typography.titleMedium
                    )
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

        is JobPhase.NeedAd -> SimpleCard(borderColor = WarnAmber) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "نفدت محاولاتك المجانية",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "شاهد إعلاناً قصيراً (15 ثانية) لتحصل على محاولة إضافية فوراً",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onWatchAd) { Text("مشاهدة إعلان") }
                    TextButton(onClick = onDismiss) { Text("لاحقاً") }
                }
            }
        }

        is JobPhase.Failed -> SimpleCard(borderColor = MaterialTheme.colorScheme.error) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = phase.message,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        }
    }
}

@Composable
private fun SimpleCard(
    borderColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        border = androidx.compose.foundation.BorderStroke(1.dp, borderColor)
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            content()
        }
    }
}

@Composable
private fun ErrorCard(message: String) {
    SimpleCard(borderColor = MaterialTheme.colorScheme.error) {
        Text(
            text = message,
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Start
        )
    }
}
