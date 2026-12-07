// ═══════════════════════════════════════════════════════════════
// وضع المعاينة التجريبي — يعمل فقط عند DEMO_FALLBACK=1 (بيئة التطوير)
// عند فشل تحليل الرابط الحقيقي (مثل حجب IP الخوادم) يُعرض نموذج توضيحي
// حتى يبقى بروتوكول الواجهة قابلاً للاختبار كاملاً. لا يُفعّل على الإنتاج.
// ═══════════════════════════════════════════════════════════════
import { spawn } from "child_process";
import type { VideoInfo } from "./ytdlp";

export function demoInfo(url: string): VideoInfo {
  const duration = 212;
  const fmt = (label: string, height: number | undefined, size: number, ext: string): any => ({
    kind: height ? "video" : "audio",
    label,
    height,
    abr: height ? undefined : parseInt(label.replace(/\D/g, ""), 10),
    ext,
    sizeBytes: size,
    selector: height ? `demo:${height}` : `demo:${label}`,
  });
  return {
    id: "demo",
    title: "نموذج تجريبي — الحلقة الأولى (معاينة وضع التطوير)",
    durationSec: duration,
    thumbnail: "/demo-thumb.svg",
    uploader: "قناة المعاينة التجريبية",
    platform: "",
    isLive: false,
    formats: [
      fmt("360p", 360, 42 * 1024 * 1024, "mp4"),
      fmt("720p", 720, 95 * 1024 * 1024, "mp4"),
      fmt("1080p", 1080, 188 * 1024 * 1024, "mp4"),
      fmt("MP3 320", undefined, 8.4 * 1024 * 1024, "mp3"),
      fmt("MP3 128", undefined, 3.4 * 1024 * 1024, "mp3"),
    ],
  };
}

/** توليد ملف تجريبي حقيقي عبر ffmpeg حتى يعمل مسار التحميل كاملاً في المعاينة */
export function generateDemoFile(
  kind: "video" | "audio",
  workDir: string
): Promise<string> {
  const out =
    kind === "video" ? `${workDir}/demo_sample.mp4` : `${workDir}/demo_audio.mp3`;
  const args =
    kind === "video"
      ? [
          "-f", "lavfi",
          "-i", "testsrc2=size=640x360:rate=24:duration=10",
          "-f", "lavfi",
          "-i", "sine=frequency=440:duration=10",
          "-c:v", "libx264",
          "-preset", "veryfast",
          "-pix_fmt", "yuv420p",
          "-c:a", "aac",
          "-shortest",
          "-y",
          out,
        ]
      : [
          "-f", "lavfi",
          "-i", "sine=frequency=523:duration=8",
          "-codec:a", "libmp3lame",
          "-b:a", "128k",
          "-y",
          out,
        ];
  return new Promise((resolve, reject) => {
    const proc = spawn("ffmpeg", args);
    let err = "";
    proc.stderr.on("data", (d) => (err += d.toString()));
    proc.on("close", (code) =>
      code === 0 ? resolve(out) : reject(new Error(`ffmpeg: ${err.slice(-200)}`))
    );
    proc.on("error", (e) => reject(new Error(e.message)));
  });
}
