// أدوات مساعدة عامة
import type { NextRequest } from "next/server";

export function getClientIp(req: NextRequest): string {
  const fwd = req.headers.get("x-forwarded-for");
  if (fwd) return fwd.split(",")[0].trim();
  return req.headers.get("x-real-ip") || "local";
}

const PLATFORMS: Array<[string[], string]> = [
  [["youtube.com", "youtu.be"], "YouTube"],
  [["x.com", "twitter.com"], "Twitter/X"],
  [["instagram.com"], "Instagram"],
  [["tiktok.com"], "TikTok"],
  [["facebook.com", "fb.watch"], "Facebook"],
  [["dailymotion.com", "dai.ly"], "Dailymotion"],
  [["vimeo.com"], "Vimeo"],
  [["reddit.com"], "Reddit"],
  [["pinterest.com"], "Pinterest"],
  [["snapchat.com"], "Snapchat"],
  [["twitch.tv"], "Twitch"],
  [["soundcloud.com"], "SoundCloud"],
];

export function detectPlatform(url: string): string {
  const u = url.toLowerCase();
  for (const [hosts, name] of PLATFORMS) {
    if (hosts.some((h) => u.includes(h))) return name;
  }
  return "أخرى";
}

export function isValidUrl(url: string): boolean {
  if (!url || url.length > 2048) return false;
  if (/[\r\n\s]/.test(url)) return false;
  try {
    const u = new URL(url);
    return u.protocol === "http:" || u.protocol === "https:";
  } catch {
    return false;
  }
}

export function formatBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return "—";
  const mb = bytes / (1024 * 1024);
  if (mb >= 1024) return `${(mb / 1024).toFixed(2)} GB`;
  if (mb >= 1) return `${mb.toFixed(1)} MB`;
  return `${(bytes / 1024).toFixed(0)} KB`;
}

export function formatDuration(seconds?: number | null): string {
  if (!seconds || seconds <= 0) return "—";
  const h = Math.floor(seconds / 3600);
  const m = Math.floor((seconds % 3600) / 60);
  const s = Math.floor(seconds % 60);
  if (h > 0)
    return `${h}:${String(m).padStart(2, "0")}:${String(s).padStart(2, "0")}`;
  return `${m}:${String(s).padStart(2, "0")}`;
}

/** اختيار عرض آمن للجودة — لا نقبل أبداً نصاً خاماً من العميل داخل أوامر النظام */
export function safeHeight(h: unknown): number | null {
  const allowed = [360, 480, 720, 1080, 1440, 2160];
  const n = Number(h);
  return allowed.includes(n) ? n : null;
}

export function safeAbr(a: unknown): number | null {
  const allowed = [320, 128];
  const n = Number(a);
  return allowed.includes(n) ? n : null;
}
