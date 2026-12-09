// ═══════════════════════════════════════════════════════════════
// محرك yt-dlp — تحليل الروابط وتحميل الفيديو والصوت
// يتطلب: yt-dlp + ffmpeg مثبتين على الخادم
// ═══════════════════════════════════════════════════════════════
import { spawn } from "child_process";
import { CONFIG } from "./config";

export interface VideoFormat {
  kind: "video" | "audio";
  label: string; // "720p" أو "MP3 320"
  height?: number;
  abr?: number;
  ext: string;
  sizeBytes: number | null;
  selector: string; // معيار yt-dlp الداخلي (لا يُقبل من العميل أبداً)
}

export interface VideoInfo {
  id: string;
  title: string;
  durationSec: number | null;
  thumbnail: string | null;
  uploader: string | null;
  platform: string;
  isLive: boolean;
  formats: VideoFormat[];
}

/** بناء أمر yt-dlp مع cookies الاختيارية */
function baseArgs(): string[] {
  const args: string[] = [
    "--no-playlist",
    "--no-warnings",
    "--socket-timeout",
    "25",
    "--retries",
    "3",
  ];
  if (CONFIG.YTDLP_COOKIES_FILE) {
    args.push("--cookies", CONFIG.YTDLP_COOKIES_FILE);
  }
  return args;
}

function run(
  args: string[],
  timeoutMs: number,
  onLine?: (line: string) => void
): Promise<{ code: number; stdout: string; stderr: string }> {
  return new Promise((resolve) => {
    const proc = spawn("yt-dlp", args, { stdio: ["ignore", "pipe", "pipe"] });
    let stdout = "";
    let stderr = "";
    const timer = setTimeout(() => {
      try {
        proc.kill("SIGKILL");
      } catch {}
    }, timeoutMs);

    proc.stdout.on("data", (d: Buffer) => {
      const text = d.toString();
      stdout += text;
      if (onLine) text.split("\n").forEach((l) => l && onLine(l));
    });
    proc.stderr.on("data", (d: Buffer) => {
      stderr += d.toString();
    });
    proc.on("close", (code) => {
      clearTimeout(timer);
      resolve({ code: code ?? -1, stdout, stderr });
    });
    proc.on("error", (e) => {
      clearTimeout(timer);
      stderr += `\nspawn error: ${e.message}`;
      resolve({ code: -1, stdout, stderr });
    });
  });
}

/** كشف حجب التحقق الآلي (يوتيوب على IP مراكز البيانات) */
function isBotCheck(errText: string): boolean {
  const e = errText.toLowerCase();
  return (
    e.includes("sign in to confirm") ||
    e.includes("not a bot") ||
    (e.includes("bot") && e.includes("check"))
  );
}

/**
 * محاولة بديلة عند التحقق الآلي: عملاء تشغيل بديلون يتفادون حجب IP الخوادم
 * (tv / android_vr / web_safari) — بدون الحاجة لملف cookies
 */
function botCheckWorkaroundArgs(): string[] {
  return [
    "--extractor-args",
    "youtube:player_client=tv,android_vr,web_safari,mweb",
    "--user-agent",
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
  ];
}

/** ترجمة أخطاء yt-dlp إلى رسائل عربية واضحة */
export function categorizeError(errText: string, maxMb: number): string {
  const e = errText.toLowerCase();
  if (e.includes("file is larger") || e.includes("max-filesize"))
    return `الملف أكبر من الحد المسموح (${maxMb} ميجابايت)`;
  if (e.includes("unsupported url")) return "هذا الرابط غير مدعوم";
  if (e.includes("video unavailable") || e.includes("not found"))
    return "الفيديو غير موجود أو محذوف";
  if (e.includes("private video")) return "الفيديو خاص — لا يمكن الوصول إليه";
  if (e.includes("sign in to confirm") || e.includes("bot"))
    return "المنصة تطلب تحققاً من هذا الخادم — أضف ملف cookies في الإعدادات";
  if (e.includes("age") && e.includes("restrict"))
    return "الفيديو مقيد بالعمر ويتطلب تسجيل دخول";
  if (e.includes("geo") && e.includes("restrict"))
    return "الفيديو محجوب جغرافياً على هذا الخادم";
  if (e.includes("live")) return "لا يمكن تحميل البث المباشر";
  if (e.includes("no video formats") || e.includes("no formats"))
    return "لا توجد صيغ قابلة للتحميل لهذا الرابط";
  if (e.includes("ffmpeg") && e.includes("not found"))
    return "ffmpeg غير مثبت على الخادم — مطلوب لدمج الجودات العالية وتحويل MP3";
  if (e.includes("enoent") || e.includes("spawn error"))
    return "yt-dlp غير مثبت على الخادم";
  if (e.includes("http error 4")) return "الرابط مرفوض من المنصة (خطأ عميل)";
  if (e.includes("http error 5")) return "المنصة تواجه مشكلة مؤقتة، أعد المحاولة";
  const clean = errText.split("\n").filter(Boolean).pop() || errText;
  return `خطأ غير متوقع: ${clean.slice(0, 140)}`;
}

// ═══════════════ التحليل ═══════════════

export async function analyzeUrl(url: string): Promise<VideoInfo> {
  const args = [
    ...baseArgs(),
    "-J",
    "--no-check-certificates",
    url,
  ];
  let { code, stdout, stderr } = await run(args, 45_000);

  // إعادة محاولة ذكية عند حجب التحقق الآلي — عملاء بديلون بدون cookies
  if ((code !== 0 || !stdout.trim()) && isBotCheck(stderr)) {
    const retry = await run(
      [...baseArgs(), ...botCheckWorkaroundArgs(), "-J", "--no-check-certificates", url],
      45_000
    );
    if (retry.code === 0 && retry.stdout.trim()) {
      code = retry.code;
      stdout = retry.stdout;
      stderr = retry.stderr;
    } else {
      stderr = retry.stderr || stderr;
    }
  }

  if (code !== 0 || !stdout.trim()) {
    throw new Error(categorizeError(stderr || stdout || "unknown", CONFIG.MAX_FILE_SIZE_MB));
  }
  const info = JSON.parse(stdout);
  return buildInfo(info);
}

function buildInfo(info: any): VideoInfo {
  const duration: number | null =
    typeof info.duration === "number" ? Math.round(info.duration) : null;
  const formats: VideoFormat[] = [];

  // جودات الفيديو — نجمعها حسب الارتفاع ونحسب الحجم التقريبي
  const byHeight = new Map<number, { vsize: number | null; hasVideo: boolean }>();
  for (const f of info.formats ?? []) {
    if (!f.height || (f.vcodec && f.vcodec === "none")) continue;
    const cur = byHeight.get(f.height) ?? { vsize: null, hasVideo: true };
    const size =
      f.filesize ?? f.filesize_approx ?? (f.tbr && duration ? Math.round((f.tbr * duration * 1000) / 8) : null);
    if (size && (!cur.vsize || size > cur.vsize)) cur.vsize = size;
    byHeight.set(f.height, cur);
  }

  // حجم الصوت المستقل (لتقدير حجم الملف المدموج)
  let bestAudioSize: number | null = null;
  for (const f of info.formats ?? []) {
    if (f.acodec && f.acodec !== "none" && (!f.vcodec || f.vcodec === "none")) {
      const size =
        f.filesize ?? f.filesize_approx ?? (f.abr && duration ? Math.round((f.abr * duration * 1000) / 8) : null);
      if (size && (!bestAudioSize || size > bestAudioSize)) bestAudioSize = size;
    }
  }

  for (const h of CONFIG.VIDEO_HEIGHTS) {
    const found = Array.from(byHeight.keys()).sort((a, b) => b - a).find((k) => k <= h);
    if (!found) continue;
    const cur = byHeight.get(found)!;
    const size =
      cur.vsize && bestAudioSize ? cur.vsize + bestAudioSize : cur.vsize ?? null;
    formats.push({
      kind: "video",
      label: `${found}p`,
      height: found,
      ext: "mp4",
      sizeBytes: size,
      selector: `bestvideo[height<=${found}][ext=mp4]+bestaudio/best[height<=${found}]/best[height<=${found}]`,
    });
    byHeight.delete(found);
  }

  // شبكة أمان: بعض المنصات تعيد مسارات فيديو بلا بيانات ارتفاع إطلاقاً —
  // نضيف خيار «أفضل جودة متاحة» (height=0) حتى لا تظهر قائمة فيديو فارغة
  if (!formats.some((f) => f.kind === "video")) {
    const hasVideoStreams = (info.formats ?? []).some(
      (f: any) => f.vcodec && f.vcodec !== "none"
    );
    if (hasVideoStreams) {
      let bestVideoSize: number | null = null;
      for (const f of info.formats ?? []) {
        if (!f.vcodec || f.vcodec === "none") continue;
        const size =
          f.filesize ??
          f.filesize_approx ??
          (f.tbr && duration ? Math.round((f.tbr * duration * 1000) / 8) : null);
        if (size && (!bestVideoSize || size > bestVideoSize)) bestVideoSize = size;
      }
      formats.unshift({
        kind: "video",
        label: "أفضل جودة متاحة",
        height: 0,
        ext: "mp4",
        sizeBytes:
          bestVideoSize && bestAudioSize
            ? bestVideoSize + bestAudioSize
            : bestVideoSize ?? null,
        selector: "bestvideo[ext=mp4]+bestaudio/best",
      });
    }
  }

  // خيارات الصوت MP3
  const hasAudio = (info.formats ?? []).some(
    (f: any) => f.acodec && f.acodec !== "none"
  );
  if (hasAudio) {
    for (const abr of CONFIG.AUDIO_BR) {
      formats.push({
        kind: "audio",
        label: `MP3 ${abr}`,
        abr,
        ext: "mp3",
        sizeBytes: duration ? Math.round((abr * duration * 1000) / 8) : null,
        selector: "bestaudio/best",
      });
    }
  }

  return {
    id: String(info.id ?? ""),
    title: String(info.title ?? "بدون عنوان").slice(0, 300),
    durationSec: duration,
    thumbnail: info.thumbnail ?? null,
    uploader: info.uploader ?? info.channel ?? null,
    platform: "",
    isLive: Boolean(info.is_live),
    formats,
  };
}

// ═══════════════ التحميل ═══════════════

export interface DownloadProgress {
  percent: number;
  speedText: string;
  etaText: string;
}

export async function downloadMedia(
  url: string,
  selector: string,
  kind: "video" | "audio",
  abr: number | null,
  workDir: string,
  onProgress?: (p: DownloadProgress) => void
): Promise<string> {
  const args = [
    ...baseArgs(),
    "-f",
    selector,
    "--max-filesize",
    String(CONFIG.MAX_FILE_SIZE_MB * 1024 * 1024),
    "--newline",
    "--progress-template",
    "dl:%(progress._percent_str)s|%(progress._speed_str)s|%(progress._eta_str)s",
    "-o",
    `${workDir}/%(id)s.%(ext)s`,
    "--no-mtime",
  ];

  if (kind === "video") {
    args.push("--merge-output-format", "mp4");
    if (CONFIG.YTDLP_COOKIES_FILE) {
      args.push("--cookies", CONFIG.YTDLP_COOKIES_FILE);
    }
  } else {
    // تحويل MP3 عبر ffmpeg
    args.push(
      "-x",
      "--audio-format",
      "mp3",
      "--audio-quality",
      `${abr ?? 320}K`
    );
  }
  args.push(url);

  let { code, stderr } = await run(args, CONFIG.DOWNLOAD_TIMEOUT_SEC * 1000, (line) => {
    if (!onProgress || !line.startsWith("dl:")) return;
    const parts = line.slice(3).trim().split("|");
    if (parts.length >= 3) {
      const percent = parseFloat(parts[0].replace("%", "").trim());
      if (!isNaN(percent)) {
        // التقرير كعدد صحيح — تطبيق أندرويد يقرأ progress كعدد صحيح
        // (كان يرسل 35.8 فينهار تحليل JSON برسالة
        //  Unexpected symbol '.' in numeric literal at path: $.job.progress)
        onProgress({
          percent: Math.round(Math.min(100, Math.max(0, percent))),
          speedText: parts[1].trim() === "Unknown" ? "" : parts[1].trim(),
          etaText: parts[2].trim() === "Unknown" ? "" : parts[2].trim(),
        });
      }
    }
  });

  // إعادة محاولة ذكية عند حجب التحقق الآلي أثناء التحميل
  if (code !== 0 && isBotCheck(stderr)) {
    const retryArgs = args.filter(
      (a, i) => !(a === url && i === args.length - 1)
    );
    const retry = await run(
      [...retryArgs, ...botCheckWorkaroundArgs(), url],
      CONFIG.DOWNLOAD_TIMEOUT_SEC * 1000,
      onProgress
        ? (line) => {
            if (!line.startsWith("dl:")) return;
            const parts = line.slice(3).trim().split("|");
            if (parts.length >= 3) {
              const percent = parseFloat(parts[0].replace("%", "").trim());
              if (!isNaN(percent)) {
                onProgress({
                  percent: Math.round(Math.min(100, Math.max(0, percent))),
                  speedText: parts[1].trim() === "Unknown" ? "" : parts[1].trim(),
                  etaText: parts[2].trim() === "Unknown" ? "" : parts[2].trim(),
                });
              }
            }
          }
        : undefined
    );
    code = retry.code;
    stderr = retry.stderr || stderr;
  }

  if (code !== 0) {
    throw new Error(categorizeError(stderr || `exit ${code}`, CONFIG.MAX_FILE_SIZE_MB));
  }

  // إيجاد الملف الناتج
  const fs = await import("fs");
  const files = fs
    .readdirSync(workDir)
    .filter((f) => !f.endsWith(".info.json") && !f.endsWith(".part"));
  if (!files.length) throw new Error("لم يُنتج yt-dlp أي ملف — أعد المحاولة");
  const picked = files
    .map((f) => ({
      f,
      t: fs.statSync(`${workDir}/${f}`).mtimeMs,
    }))
    .sort((a, b) => b.t - a.t)[0].f;
  return `${workDir}/${picked}`;
}
