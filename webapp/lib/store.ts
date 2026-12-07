// ═══════════════════════════════════════════════════════════════
// مخزن الحالة: المحاولات + الإعلانات + حد المعدل
// يعمل في الذاكرة مع حفظ دوري إلى ملف مؤقت (يصمد أمام إعادة التشغيل الساخن)
// ملاحظة: للنشر على عدة نسخ (Horizontal scaling) استبدل هذا الملف بـ Redis
// ═══════════════════════════════════════════════════════════════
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

const g = globalThis as unknown as {
  __vdDevices?: Map<string, DeviceState>;
  __vdRate?: Map<string, number[]>;
  __vdSaveTimer?: NodeJS.Timeout;
};

const devices: Map<string, DeviceState> = g.__vdDevices ?? new Map();
const rateBuckets: Map<string, number[]> = g.__vdRate ?? new Map();
g.__vdDevices = devices;
g.__vdRate = rateBuckets;

const STATE_FILE = "/tmp/vdweb_devices.json";
const DAY_MS = 24 * 60 * 60 * 1000;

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
      const obj: Record<string, DeviceState> = {};
      devices.forEach((v, k) => (obj[k] = v));
      require("fs").writeFileSync(STATE_FILE, JSON.stringify(obj));
    } catch {}
  }, 10000);
  g.__vdSaveTimer.unref?.();
}
// تحميل الحالة المحفوظة عند أول إقلاع
try {
  const fs = require("fs") as typeof import("fs");
  if (fs.existsSync(STATE_FILE)) {
    const parsed = JSON.parse(fs.readFileSync(STATE_FILE, "utf8"));
    for (const [k, v] of Object.entries(parsed)) devices.set(k, v as DeviceState);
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
}

export function getQuota(deviceId: string): Quota {
  const d = getDevice(deviceId);
  const freeAvailable =
    d.freeUsedAt === null || Date.now() - d.freeUsedAt >= DAY_MS;
  const resetsAtMs =
    freeAvailable || d.freeUsedAt === null ? null : d.freeUsedAt + DAY_MS;
  return {
    freeAvailable,
    extraAttempts: d.extraAttempts,
    totalAttempts: (freeAvailable ? 1 : 0) + d.extraAttempts,
    canDownload: freeAvailable || d.extraAttempts > 0,
    resetsAtMs,
    adsWatchedToday: d.adCount,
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

// ═══════════════ مكافأة الإعلان ═══════════════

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

// ═══════════════ حد المعدل لكل IP ═══════════════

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

// تنظيف الأجهزة الخاملة (أكبر من 7 أيام) كل ساعة
if (!(globalThis as any).__vdSweeper) {
  const t = setInterval(() => {
    const cutoff = Date.now() - 7 * DAY_MS;
    devices.forEach((v, k) => {
      if (v.createdAt < cutoff && v.extraAttempts === 0) devices.delete(k);
    });
  }, 60 * 60 * 1000);
  t.unref?.();
  (globalThis as any).__vdSweeper = t;
}
