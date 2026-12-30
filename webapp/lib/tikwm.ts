// ═══════════════════════════════════════════════════════════════
// مسار TikTok بدون علامة مائية — عبر واجهة tikwm.com
// نفس مسار بوت تيليجرام المُجرّب (bot.py::_download_tiktok_tikwm):
//   1) طلب JSON من tikwm → معرّف الفيديو + روابط بلا علامة
//   2) تنزيل مرشّح بالترتيب: رابط HD الداخلي ثم hdplay ثم play
//   3) عند فشل كل المرشّحات يُرمى خطأ — الطابور يعود لـ yt-dlp تلقائياً
// ═══════════════════════════════════════════════════════════════
import fs from "fs";
import { Readable } from "stream";
import { pipeline } from "stream/promises";
import { CONFIG } from "./config";

const TIKWM_API = "https://www.tikwm.com/api/";
const TIKWM_HEADERS: Record<string, string> = {
  "User-Agent":
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
  Referer: "https://www.tikwm.com/",
  Accept: "application/json, text/plain, */*",
};

/** هل الرابط من تيك توك (عادي أو مختصر)؟ */
export function isTikTokUrl(url: string): boolean {
  const u = url.toLowerCase();
  return u.includes("tiktok.com") || u.includes("vt.tiktok.com");
}

interface TikwmData {
  code?: number;
  msg?: string;
  data?: {
    id?: string;
    title?: string;
    play?: string;
    hdplay?: string;
    wmplay?: string;
  };
}

/** تنزيل فيديو TikTok بلا علامة مائية — يعيد مسار الملف المحلي */
export async function downloadTikTokNowm(
  url: string,
  workDir: string,
  onProgress?: (percent: number) => void
): Promise<{ filePath: string; title: string }> {
  const api = `${TIKWM_API}?url=${encodeURIComponent(url)}&hd=1`;
  const res = await fetch(api, {
    headers: TIKWM_HEADERS,
    signal: AbortSignal.timeout(20_000),
  });
  if (!res.ok) throw new Error(`tikwm: HTTP ${res.status}`);
  const json = (await res.json()) as TikwmData;
  if (json.code !== 0 || !json.data) {
    throw new Error(`tikwm: ${json.msg || "فشل الاستجابة"}`);
  }
  const video = json.data;
  const title = (video.title || "tiktok").slice(0, 100);
  const videoId = (video.id || "").trim();

  // مرشّحات الروابط بالترتيب: HD الداخلي → hdplay → play (كلها بلا علامة)
  const candidates: string[] = [];
  if (videoId) candidates.push(`https://www.tikwm.com/video/media/hd/${videoId}.mp4`);
  for (const key of ["hdplay", "play"] as const) {
    const v = video[key];
    if (v) candidates.push(v.startsWith("//") ? `https:${v}` : v);
  }
  if (!candidates.length) throw new Error("tikwm: لا توجد روابط بلا علامة مائية");

  const maxBytes = CONFIG.MAX_FILE_SIZE_MB * 1024 * 1024;
  let lastError = "tikwm: فشل تنزيل الفيديو";

  for (const candidate of candidates) {
    const filePath = `${workDir}/tiktok_nowm_${Date.now()}.mp4`;
    try {
      const dl = await fetch(candidate, {
        headers: { ...TIKWM_HEADERS, Referer: "https://www.tikwm.com/" },
        signal: AbortSignal.timeout(CONFIG.DOWNLOAD_TIMEOUT_SEC * 1000),
      });
      if (!dl.ok || !dl.body) throw new Error(`HTTP ${dl.status}`);
      const expected = Number(dl.headers.get("content-length") || 0);
      let written = 0;
      let lastReported = -1;

      const source = Readable.fromWeb(
        dl.body as unknown as import("stream/web").ReadableStream
      );
      source.on("data", (chunk: Buffer) => {
        written += chunk.length;
        if (written > maxBytes) {
          source.destroy(new Error(`الحجم يتجاوز ${CONFIG.MAX_FILE_SIZE_MB} ميجابايت`));
          return;
        }
        if (onProgress && expected > 0) {
          const pct = Math.min(99, Math.round((written * 100) / expected));
          if (pct !== lastReported) {
            lastReported = pct;
            onProgress(pct);
          }
        }
      });
      await pipeline(source, fs.createWriteStream(filePath));

      const size = fs.statSync(filePath).size;
      if (size <= 0) throw new Error("ملف فارغ");
      if (size > maxBytes) {
        fs.unlinkSync(filePath);
        throw new Error(`الحجم يتجاوز ${CONFIG.MAX_FILE_SIZE_MB} ميجابايت`);
      }
      onProgress?.(100);
      return { filePath, title };
    } catch (e) {
      lastError = e instanceof Error ? e.message : String(e);
      try {
        if (fs.existsSync(filePath)) fs.unlinkSync(filePath);
      } catch {}
    }
  }
  throw new Error(lastError);
}
