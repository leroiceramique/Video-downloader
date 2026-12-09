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

// محارف غير مرئية تلصق أحياناً مع روابط النسخ (اتجاه النص، صفر العرض…)
// + محارف التحكم غير المطبوعة (لا تشمل المسافات العادية ولا السطر الجديد)
const INVISIBLE_RE =
  /[\u0000-\u0008\u000B-\u001F\u007F-\u009F\u200B-\u200F\u202A-\u202E\u2066-\u2069\uFEFF\u00AD]/g;
const URL_IN_TEXT_RE = /https?:\/\/[^\s<>"'`]+/i;
const BARE_HOST_RE = /^(www\.)?[\w-]+(\.[\w-]{2,})+/i;
// علامات الترقيم اللاصقة — تشمل الفواصل العربية «،» و«؟»
const TRAILING_PUNCT_RE = /[)\]}>,.;:!?'»…،؟!]+$/;

/**
 * استخراج الرابط من أي نص ملصوق — يصلح مشكلة «رابط غير صالح»
 * عندما ينسخ المستخدم الرابط مع نص محيط (تعليق/هاشتاق/علامات ترقيم):
 *   "شاهد هذا! https://vm.tiktok.com/ZMxxx/ 🔥" → "https://vm.tiktok.com/ZMxxx/"
 * كما يقبل روابط بلا بروتوكول مثل "www.tiktok.com/@user/video/1".
 */
export function extractUrl(input: string): string {
  let s = (input ?? "").replace(INVISIBLE_RE, "").trim();
  const m = s.match(URL_IN_TEXT_RE);
  if (m) {
    s = m[0];
  } else if (!/^https?:\/\//i.test(s) && BARE_HOST_RE.test(s)) {
    s = "https://" + s;
  }
  // علامات ترقيم لاصقة في نهاية الرابط (من اقتباسات النص)
  s = s.replace(TRAILING_PUNCT_RE, "");
  return s.trim();
}

export function isValidUrl(url: string): boolean {
  if (!url || url.length > 2048) return false;
  if (/[\r\n\s]/.test(url)) return false;
  try {
    const u = new URL(url);
    if (u.protocol !== "http:" && u.protocol !== "https:") return false;
    // يجب وجود اسم مضيف حقيقي (يمنع "http://" الفارغ)
    return u.hostname.length > 0 && u.hostname.includes(".");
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

/**
 * اختيار ارتفاع آمن — لا نقبل أبداً نصاً خاماً من العميل داخل أوامر النظام.
 * نقبل أي ارتفاع صحيح 0..4320 بدل قائمة ثابتة، لأن المنصات تعيد ارتفاعات
 * غير قياسية للفيديو العمودي (مثل TikTok: 1024p) كان الخادم يرفضها سابقاً
 * بخطأ «جودة غير مدعومة». القيمة 0 تعني «أفضل جودة متاحة بلا سقف».
 */
export function safeHeight(h: unknown): number | null {
  const n = Math.round(Number(h));
  if (!Number.isFinite(n) || n < 0 || n > 4320) return null;
  return n;
}

export function safeAbr(a: unknown): number | null {
  const allowed = [320, 128];
  const n = Number(a);
  return allowed.includes(n) ? n : null;
}
