// ═══════════════════════════════════════════════════════════════
// طابور التحميل — مقاومة الضغط
// - عدد محدود من المهام المتزامنة (حماية الذاكرة والموارد)
// - طابور FIFO بحجم أقصى مع معرفة موقع المستخدم فيه
// - تحليل النتائج: استرجاع المحاولة تلقائياً عند فشل خارق عن إرادة المستخدم
// - منظّف دوري يحذف الملفات القديمة والوظائف المنتهية
// ═══════════════════════════════════════════════════════════════
import { CONFIG } from "./config";
import { downloadMedia, DownloadProgress } from "./ytdlp";
import { downloadTikTokNowm, isTikTokUrl } from "./tikwm";
import { generateDemoFile } from "./demo";
import { refundAttempt } from "./store";
import fs from "fs";

export type JobStatus =
  | "queued"
  | "downloading"
  | "processing"
  | "ready"
  | "failed"
  | "delivered";

export interface Job {
  id: string;
  status: JobStatus;
  progress: number;
  speedText: string;
  etaText: string;
  position: number; // الموقع في الطابور (0 = التالي)
  title: string;
  formatLabel: string;
  kind: "video" | "audio";
  url: string;
  height: number | null;
  abr: number | null;
  demo: boolean;
  // طلب صريح بالتحميل بدون علامة مائية (تيك توك عبر tikwm)
  nowm: boolean;
  deviceId: string;
  filePath: string | null;
  fileName: string | null;
  sizeBytes: number | null;
  error: string | null;
  createdAt: number;
  finishedAt: number | null;
}

const g = globalThis as unknown as {
  __vdJobs?: Map<string, Job>;
  __vdQueue?: string[];
  __vdActive?: number;
  __vdWorker?: boolean;
  __vdSweeper?: NodeJS.Timeout;
};

const jobs: Map<string, Job> = g.__vdJobs ?? new Map();
const queue: string[] = g.__vdQueue ?? [];
let active = g.__vdActive ?? 0;
g.__vdJobs = jobs;
g.__vdQueue = queue;
g.__vdActive = active;

const WORK_ROOT = "/tmp/vdweb_jobs";
fs.mkdirSync(WORK_ROOT, { recursive: true });

function nextId(): string {
  return (
    Date.now().toString(36) + Math.random().toString(36).slice(2, 8)
  ).toUpperCase();
}

export function queueStats() {
  return { active, waiting: queue.length, total: jobs.size };
}

export function getJob(id: string): Job | null {
  return jobs.get(id) ?? null;
}

/** إضافة مهمة تحميل إلى الطابور */
export function enqueueJob(params: {
  url: string;
  kind: "video" | "audio";
  height: number | null;
  abr: number | null;
  title: string;
  formatLabel: string;
  demo: boolean;
  nowm?: boolean;
  deviceId: string;
}): { ok: boolean; job?: Job; reason?: string } {
  if (queue.length + active >= CONFIG.MAX_QUEUE_SIZE) {
    return { ok: false, reason: "الطابور ممتلئ حالياً — انتظر دقيقة وأعد المحاولة" };
  }
  const job: Job = {
    id: nextId(),
    status: "queued",
    progress: 0,
    speedText: "",
    etaText: "",
    position: queue.length + active,
    title: params.title,
    formatLabel: params.formatLabel,
    kind: params.kind,
    url: params.url,
    height: params.height,
    abr: params.abr,
    demo: params.demo,
    nowm: params.nowm === true,
    deviceId: params.deviceId,
    filePath: null,
    fileName: null,
    sizeBytes: null,
    error: null,
    createdAt: Date.now(),
    finishedAt: null,
  };
  jobs.set(job.id, job);
  queue.push(job.id);
  runWorker();
  return { ok: true, job };
}

/** إلغاء مهمة — يعيد المحاولة للمستخدم */
export function cancelJob(id: string): boolean {
  const job = jobs.get(id);
  if (!job) return false;
  if (job.status === "queued") {
    const i = queue.indexOf(id);
    if (i >= 0) queue.splice(i, 1);
    job.status = "failed";
    job.error = "أُلغيت بواسطة المستخدم";
    job.finishedAt = Date.now();
    refundAttempt(job.deviceId);
    recomputePositions();
    return true;
  }
  return false;
}

function recomputePositions() {
  queue.forEach((id, i) => {
    const j = jobs.get(id);
    if (j) j.position = i + active;
  });
}

// ═══ عامل الطابور ═══

function runWorker() {
  const g2 = globalThis as unknown as { __vdWorker?: boolean };
  if (g2.__vdWorker) return;
  g2.__vdWorker = true;
  const pump = () => {
    while (active < CONFIG.MAX_CONCURRENT_DOWNLOADS && queue.length) {
      const id = queue.shift()!;
      const job = jobs.get(id);
      if (!job) continue;
      active = g.__vdActive = active + 1;
      recomputePositions();
      processJob(job)
        .catch((e) => {
          job.status = "failed";
          job.error = e instanceof Error ? e.message : String(e);
          job.finishedAt = Date.now();
          // فشل خارق عن إرادة المستخدم → استرجاع المحاولة
          refundAttempt(job.deviceId);
        })
        .finally(() => {
          active = g.__vdActive = active - 1;
          cleanupJobDir(job);
          pump();
        });
    }
    if (active === 0 && !queue.length) {
      g2.__vdWorker = false;
    }
  };
  pump();
}

function cleanupJobDir(job: Job) {
  // حذف مجلد العمل المؤقت بعد الانتهاء (الملف الجاهز يُنسخ إلى مجلد التسليم)
  try {
    const dir = `${WORK_ROOT}/${job.id}`;
    if (fs.existsSync(dir)) fs.rmSync(dir, { recursive: true, force: true });
  } catch {}
}

async function processJob(job: Job) {
  const dir = `${WORK_ROOT}/${job.id}`;
  fs.mkdirSync(dir, { recursive: true });
  job.status = "downloading";

  let outPath: string | null = null;
  if (job.demo) {
    // محاكاة تقدم واقعي مع توليد ملف تجريبي
    for (let p = 8; p <= 90; p += 12) {
      job.progress = p;
      job.speedText = "12.4MiB/s";
      await new Promise((r) => setTimeout(r, 350));
    }
    outPath = await generateDemoFile(job.kind, dir);
  } else {
    // الارتفاع 0 = «أفضل جودة متاحة» بلا سقف ارتفاع؛ و/أفضل في النهاية
    // شبكة أمان تضمن نجاح التحميل حتى لو لم يطابق أي ارتفاع
    const selector =
      job.kind === "video"
        ? job.height && job.height > 0
          ? `bestvideo[height<=${job.height}][ext=mp4]+bestaudio/best[height<=${job.height}]/best`
          : "bestvideo[ext=mp4]+bestaudio/best"
        : "bestaudio/best";

    const onYtdlpProgress = (p: DownloadProgress) => {
      job.progress = p.percent;
      job.speedText = p.speedText;
      job.etaText = p.etaText;
    };

    let done = false;

    // ─── تيك توك بلا علامة مائية: مسار tikwm أولاً ───
    // سريع من مراكز البيانات (yt-dlp على تيك توك كثيراً ما يعلق أو يُحجب)
    // وفشله الوحيد يعيد التدفق إلى yt-dlp تلقائياً — لا فشل نهائي مضاف
    if (job.kind === "video" && (job.nowm || isTikTokUrl(job.url))) {
      try {
        const r = await downloadTikTokNowm(job.url, dir, (pct) => {
          job.progress = pct;
          job.speedText = "";
          job.etaText = "";
        });
        outPath = r.filePath;
        done = true;
      } catch {
        // tikwm فشل (منشور صور/حجب مؤقت) → yt-dlp أدناه
      }
    }

    // ─── المسار العام yt-dlp ───
    if (!done) {
      try {
        outPath = await downloadMedia(
          job.url,
          selector,
          job.kind,
          job.abr,
          dir,
          onYtdlpProgress
        );
      } catch (e) {
        // شبكة أمان ثانية: فشل محدد الارتفاع المحدد → أفضل جودة متاحة
        if (job.kind === "video" && selector !== "bestvideo[ext=mp4]+bestaudio/best") {
          outPath = await downloadMedia(
            job.url,
            "bestvideo[ext=mp4]+bestaudio/best",
            job.kind,
            job.abr,
            dir,
            onYtdlpProgress
          );
        } else {
          throw e;
        }
      }
    }
  }

  if (!outPath) {
    throw new Error("لم يُنتَج أي ملف من التحميل — أعد المحاولة");
  }

  // MP3 يحتاج مرحلة تحويل بعد التنزيل (يديرها yt-dlp داخلياً في downloadMedia)
  job.status = "ready";
  job.progress = 100;

  // نقل الملف إلى مجلد التسليم
  const deliverDir = `${WORK_ROOT}/ready`;
  fs.mkdirSync(deliverDir, { recursive: true });
  const safeTitle = job.title.replace(/[\\/:*?"<>|]/g, "").slice(0, 80).trim() || "download";
  const ext = job.kind === "video" ? "mp4" : "mp3";
  const fileName = `${safeTitle}.${ext}`;
  const dest = `${deliverDir}/${job.id}_${ext}`;
  fs.copyFileSync(outPath, dest);
  job.filePath = dest;
  job.fileName = fileName;
  job.sizeBytes = fs.statSync(dest).size;
  job.finishedAt = Date.now();
}

// ═══ المنظّف الدوري ═══
if (!g.__vdSweeper) {
  g.__vdSweeper = setInterval(() => {
    const now = Date.now();
    // حذف الملفات الجاهزة غير المسلّمة بعد 30 دقيقة
    try {
      fs.readdirSync(`${WORK_ROOT}/ready`).forEach((f) => {
        const p = `${WORK_ROOT}/ready/${f}`;
        if (now - fs.statSync(p).mtimeMs > 30 * 60 * 1000) {
          fs.unlinkSync(p);
        }
      });
    } catch {}
    // أرشفة الوظائف القديمة
    jobs.forEach((j, id) => {
      if (j.finishedAt && now - j.finishedAt > 2 * 60 * 60 * 1000) {
        if (j.filePath) {
          try {
            fs.unlinkSync(j.filePath);
          } catch {}
        }
        jobs.delete(id);
      }
    });
  }, 5 * 60 * 1000);
  g.__vdSweeper.unref?.();
}
