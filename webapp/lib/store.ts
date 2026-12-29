// ═══════════════════════════════════════════════════════════════
// مخزن الحالة: المحاولات + الإعلانات + الجلسات + منع Replay + حد المعدل
// يعمل في الذاكرة مع حفظ دوري إلى ملف مؤقت (يصمد أمام إعادة التشغيل الساخن)
// ملاحظة: للنشر على عدة نسخ (Horizontal scaling) استبدل هذا الملف بـ Redis
// ═══════════════════════════════════════════════════════════════
import crypto from "crypto";
import { CONFIG } from "./config";

interface DeviceState {
  freeUsedAt: number | null; // آخر استخدام للمحاولة المجانية
  extraAttempts: number; // محاولات مكتسبة من الإعلانات
  lastAdAt: number; // آخر مكافأة إعلانية
  adDate: string; // تاريخ عدّاد الإعلانات (UTC)
  adCount: number; // عدد الإعلانات اليوم
  downloads: number;
  createdAt: number;
}

/** جلسة مشاهدة إعلان ويب — زمنها يُقاس بساعة الخادم حصراً */
interface AdSession {
  deviceId: string;
  startedAt: number;
  durationSec: number;
  used: boolean;
}

const g = globalThis as unknown as {
  __vdDevices?: Map<string, DeviceState>;
  __vdRate?: Map<string, number[]>;
  __vdSsv?: Map<string, number>; // transaction_id → أول ظهور (منع Replay)
  __vdSessions?: Map<string, AdSession>;
  __vdAdCfg?: { code: string; durationSec: number } | null;
  __vdSaveTimer?: NodeJS.Timeout;
};

const devices: Map<string, DeviceState> = g.__vdDevices ?? new Map();
const rateBuckets: Map<string, number[]> = g.__vdRate ?? new Map();
const ssvTransactions: Map<string, number> = g.__vdSsv ?? new Map();
const adSessions: Map<string, AdSession> = g.__vdSessions ?? new Map();
g.__vdDevices = devices;
g.__vdRate = rateBuckets;
g.__vdSsv = ssvTransactions;
g.__vdSessions = adSessions;

const STATE_FILE = "/tmp/vdweb_devices.json";
const DAY_MS = 24 * 60 * 60 * 1000;
const SESSION_TTL_MS = 15 * 60 * 1000; // جلسة يتيمة تُحذف بعد 15 دقيقة
const SSV_TTL_MS = 7 * DAY_MS; // معرّفات المعاملات تُحفظ 7 أيام ضد إعادة الإرسال

function todayUTC(): string {
  return new Date().toISOString().slice(0, 10);
}

function getDevice(deviceId: string): DeviceState {
  let d = devices.get(deviceId);
  if (!d) {
    d = {
      freeUsedAt: null,
      extraAttempts: 0,
      lastAdAt: 0,
      adDate: todayUTC(),
      adCount: 0,
      downloads: 0,
      createdAt: Date.now(),
    };
    devices.set(deviceId, d);
  }
  if (d.adDate !== todayUTC()) {
    d.adDate = todayUTC();
    d.adCount = 0;
  }
  return d;
}

// حفظ دوري (كل 10 ثوانٍ إن تغيّر شيء)
let dirty = false;
function markDirty() {
  dirty = true;
}
if (!g.__vdSaveTimer) {
  g.__vdSaveTimer = setInterval(() => {
    if (!dirty) return;
    dirty = false;
    try {
      const obj: Record<string, unknown> = {
        devices: Object.fromEntries(devices),
        ssv: Object.fromEntries(ssvTransactions),
      };
      require("fs").writeFileSync(STATE_FILE, JSON.stringify(obj));
    } catch {}
  }, 10000);
  g.__vdSaveTimer.unref?.();
}
// تحميل الحالة المحفوظة عند أول إقلاع
try {
  const fs = require("fs") as typeof import("fs");
  if (fs.existsSync(STATE_FILE)) {
    const parsed = JSON.parse(fs.readFileSync(STATE_FILE, "utf8")) as {
      devices?: Record<string, DeviceState>;
      ssv?: Record<string, number>;
      // صيغة قديمة: الأجهزة كانت تُحفظ في الجذر مباشرة
      freeUsedAt?: unknown;
    };
    if (parsed.devices) {
      for (const [k, v] of Object.entries(parsed.devices)) devices.set(k, v as DeviceState);
    } else if (parsed.freeUsedAt !== undefined) {
      for (const [k, v] of Object.entries(
        parsed as unknown as Record<string, DeviceState>
      )) {
        devices.set(k, v);
      }
    }
    if (parsed.ssv) {
      for (const [k, v] of Object.entries(parsed.ssv)) ssvTransactions.set(k, v);
    }
  }
} catch {}

// ═══════════════ المحاولات ═══════════════

export interface Quota {
  freeAvailable: boolean;
  extraAttempts: number;
  totalAttempts: number;
  canDownload: boolean;
  resetsAtMs: number | null; // موعد تجدد المحاولة المجانية
  adsWatchedToday: number;
  /** الثواني المتبقية قبل السماح بإعلان جديد — 0 = مسموح (حقيقة الخادم) */
  secondsUntilNextAd: number;
}

export function getQuota(deviceId: string): Quota {
  const d = getDevice(deviceId);
  const freeAvailable =
    d.freeUsedAt === null || Date.now() - d.freeUsedAt >= DAY_MS;
  const resetsAtMs =
    freeAvailable || d.freeUsedAt === null ? null : d.freeUsedAt + DAY_MS;
  const elapsedSec = Math.floor((Date.now() - d.lastAdAt) / 1000);
  const waitSec =
    d.lastAdAt === 0 ? 0 : Math.max(0, CONFIG.AD_MIN_INTERVAL_SEC - elapsedSec);
  return {
    freeAvailable,
    extraAttempts: d.extraAttempts,
    totalAttempts: (freeAvailable ? 1 : 0) + d.extraAttempts,
    canDownload: freeAvailable || d.extraAttempts > 0,
    resetsAtMs,
    adsWatchedToday: d.adCount,
    secondsUntilNextAd: waitSec,
  };
}

/** يستهلك محاولة واحدة. يعيد true عند النجاح */
export function consumeAttempt(deviceId: string): boolean {
  const d = getDevice(deviceId);
  const freeAvailable =
    d.freeUsedAt === null || Date.now() - d.freeUsedAt >= DAY_MS;
  if (freeAvailable) {
    d.freeUsedAt = Date.now();
    d.downloads += 1;
    markDirty();
    return true;
  }
  if (d.extraAttempts > 0) {
    d.extraAttempts -= 1;
    d.downloads += 1;
    markDirty();
    return true;
  }
  return false;
}

/** استرجاع المحاولة عند فشل التحميل لسبب خارق عن إرادة المستخدم */
export function refundAttempt(deviceId: string): void {
  const d = getDevice(deviceId);
  d.extraAttempts += 1; // يعاد كمحاولة فورية بدل انتظار التجدد اليومي
  markDirty();
}

// ═══════════════ مكافأة الإعلان — مساران ═══════════════
// 1) SSV (AdMob حقيقي): Google تتحقق من التوقيع → grantSsvReward
//    كل مكافأة مُتحقّقة = إيراد إعلاني فعلي → يتجاوز الفاصل الزمني
//    مع بقاء السقف اليومي ساري الحماية.
// 2) إعلان ويب بديل: جلسة بساعة الخادم + الفاصل + السقف → grantAdReward

function capReached(deviceId: string): boolean {
  return getDevice(deviceId).adCount >= CONFIG.AD_DAILY_CAP;
}

/** منح مكافأة إعلان AdMob بعد نجاح التحقق من خوادم Google (SSV) */
export function grantSsvReward(
  deviceId: string
): { ok: boolean; reason?: string; quota: Quota } {
  if (capReached(deviceId)) {
    return {
      ok: false,
      reason: "بلغت الحد اليومي الأقصى للإعلانات",
      quota: getQuota(deviceId),
    };
  }
  const d = getDevice(deviceId);
  d.lastAdAt = Date.now();
  d.adCount += 1;
  d.extraAttempts += 1;
  markDirty();
  return { ok: true, quota: getQuota(deviceId) };
}

/** منح مكافأة إعلان الويب البديل — بعد اجتياز تحقق الجلسة */
export function grantAdReward(
  deviceId: string
): { ok: boolean; reason?: string; quota: Quota } {
  const d = getDevice(deviceId);
  const now = Date.now();
  if (now - d.lastAdAt < CONFIG.AD_MIN_INTERVAL_SEC * 1000) {
    return {
      ok: false,
      reason: "انتظر قليلاً بين كل إعلان ومكافأته",
      quota: getQuota(deviceId),
    };
  }
  if (d.adCount >= CONFIG.AD_DAILY_CAP) {
    return {
      ok: false,
      reason: "بلغت الحد اليومي الأقصى للإعلانات",
      quota: getQuota(deviceId),
    };
  }
  d.lastAdAt = now;
  d.adCount += 1;
  d.extraAttempts += 1;
  markDirty();
  return { ok: true, quota: getQuota(deviceId) };
}

// ═══════════════ منع إعادة الإرسال (SSV Replay) ═══════════════

export function hasSsvTransaction(transactionId: string): boolean {
  const t = ssvTransactions.get(transactionId);
  if (t === undefined) return false;
  if (Date.now() - t > SSV_TTL_MS) {
    ssvTransactions.delete(transactionId);
    return false;
  }
  return true;
}

export function markSsvTransaction(transactionId: string): void {
  ssvTransactions.set(transactionId, Date.now());
  markDirty();
}

// ═══════════════ إعدادات إعلان الويب (لوحة المالك الخادمية) ═══════════════

export interface AdConfig {
  available: boolean;
  durationSec: number;
  code: string;
  source: "admin" | "env" | "none";
}

function clampDuration(sec: number): number {
  return Math.min(120, Math.max(5, Math.round(sec || CONFIG.WEB_AD_DURATION_SEC)));
}

export function getAdConfig(): AdConfig {
  const stored = g.__vdAdCfg ?? null;
  const code = (stored?.code ?? CONFIG.WEB_AD_CODE ?? "").trim();
  const durationSec = clampDuration(stored?.durationSec ?? CONFIG.WEB_AD_DURATION_SEC);
  const available = code.length > 0;
  return {
    available,
    durationSec,
    code,
    source: available ? (stored?.code ? "admin" : "env") : "none",
  };
}

export function setAdConfig(code: string, durationSec: number): AdConfig {
  g.__vdAdCfg = { code: (code ?? "").trim(), durationSec: clampDuration(durationSec) };
  markDirty();
  return getAdConfig();
}

// ═══════════════ جلسات مشاهدة إعلان الويب ═══════════════

export function createAdSession(deviceId: string): {
  ok: boolean;
  sessionId?: string;
  durationSec?: number;
  reason?: string;
} {
  const cfg = getAdConfig();
  if (!cfg.available) {
    return { ok: false, reason: "لا يوجد إعلان متاح حالياً، حاول بعد قليل" };
  }
  const d = getDevice(deviceId);
  const now = Date.now();
  if (now - d.lastAdAt < CONFIG.AD_MIN_INTERVAL_SEC * 1000) {
    return {
      ok: false,
      reason: "انتظر قليلاً بين كل إعلان ومكافأته",
    };
  }
  if (d.adCount >= CONFIG.AD_DAILY_CAP) {
    return { ok: false, reason: "بلغت الحد اليومي الأقصى للإعلانات" };
  }
  const sessionId = crypto.randomUUID();
  adSessions.set(sessionId, {
    deviceId,
    startedAt: now,
    durationSec: cfg.durationSec,
    used: false,
  });
  return { ok: true, sessionId, durationSec: cfg.durationSec };
}

/**
 * استهلاك الجلسة عند طلب المكافأة — مدة المشاهدة تُقاس بساعة الخادم حصراً،
 * وهامش ثانيتين فقط لتفاوت الشبكة.
 */
export function consumeAdSession(
  sessionId: string,
  deviceId: string
): { ok: boolean; reason?: string } {
  const s = adSessions.get(sessionId);
  if (!s) return { ok: false, reason: "جلسة الإعلان غير موجودة — أعد المحاولة" };
  if (s.deviceId !== deviceId) return { ok: false, reason: "الجلسة لا تخص هذا الجهاز" };
  if (s.used) return { ok: false, reason: "استُخدمت هذه الجلسة مسبقاً" };
  const elapsedSec = (Date.now() - s.startedAt) / 1000;
  if (elapsedSec + 2 < s.durationSec) {
    return { ok: false, reason: "لم تكتمل مدة مشاهدة الإعلان" };
  }
  s.used = true;
  adSessions.delete(sessionId);
  return { ok: true };
}

// ═══════════════ حد المعدل لكل IP ولكل (IP + جهاز) ═══════════════

export function rateLimit(key: string, limitPerMin: number): boolean {
  const now = Date.now();
  const windowMs = 60_000;
  let arr = rateBuckets.get(key);
  if (!arr) {
    arr = [];
    rateBuckets.set(key, arr);
  }
  // تنظيف القديم
  while (arr.length && now - arr[0] > windowMs) arr.shift();
  if (arr.length >= limitPerMin) return false;
  arr.push(now);
  return true;
}

/** حد معدل مزدوج: لكل (IP + deviceId) — يعقّد تزوير الترويسة بتبديل الأجهزة */
export function rateLimitPair(ip: string, deviceId: string, limitPerMin: number): boolean {
  return rateLimit(`dev:${deviceId}:${ip}`, limitPerMin);
}

// ═══════════════ التنظيف الدوري ═══════════════

// تنظيف الأجهزة الخاملة (أكبر من 7 أيام) + الجلسات اليتيمة + المعاملات القديمة كل ساعة
if (!(globalThis as any).__vdSweeper) {
  const t = setInterval(() => {
    const cutoff = Date.now() - 7 * DAY_MS;
    devices.forEach((v, k) => {
      if (v.createdAt < cutoff && v.extraAttempts === 0) devices.delete(k);
    });
    const now = Date.now();
    adSessions.forEach((s, k) => {
      if (now - s.startedAt > SESSION_TTL_MS) adSessions.delete(k);
    });
    ssvTransactions.forEach((t0, k) => {
      if (now - t0 > SSV_TTL_MS) ssvTransactions.delete(k);
    });
  }, 60 * 60 * 1000);
  t.unref?.();
  (globalThis as any).__vdSweeper = t;
}
