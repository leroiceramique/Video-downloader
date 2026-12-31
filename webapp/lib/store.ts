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

/** جلسة مشاهدة إعلان — زمنها يُقاس بساعة الخادم حصراً */
export interface AdSession {
  deviceId: string;
  startedAt: number;
  durationSec: number;
  used: boolean;
  /** مُنحت المكافأة فعلاً (مباشرة أو عبر S2S Postback) — يمنع المنح المزدوج */
  granted: boolean;
}

/** مزوّدات الإعلانات المقبولة — قرار الخادم يصل للعميل عبر config/session */
export const AD_PROVIDERS = ["startio", "webview", "admob", "disabled"] as const;
export type AdProviderKind = (typeof AD_PROVIDERS)[number];

/** إعداد الإعلان المخزّن في ذاكرة الخادم — يُحفظ دورياً في الملف المؤقت */
interface StoredAdConfig {
  provider?: string;
  code: string;
  durationSec: number;
  startioAppId?: string;
}

const g = globalThis as unknown as {
  __vdDevices?: Map<string, DeviceState>;
  __vdRate?: Map<string, number[]>;
  __vdSsv?: Map<string, number>; // transaction_id → أول ظهور (منع Replay)
  __vdSessions?: Map<string, AdSession>;
  __vdNewDev?: Map<string, string[]>; // "ip|YYYY-MM-DD" → أجهزة سُجلت اليوم
  __vdAdCfg?: StoredAdConfig | null;
  __vdSaveTimer?: NodeJS.Timeout;
};

const devices: Map<string, DeviceState> = g.__vdDevices ?? new Map();
const rateBuckets: Map<string, number[]> = g.__vdRate ?? new Map();
const ssvTransactions: Map<string, number> = g.__vdSsv ?? new Map();
const adSessions: Map<string, AdSession> = g.__vdSessions ?? new Map();
const newDevicesByIp: Map<string, string[]> = g.__vdNewDev ?? new Map();
g.__vdDevices = devices;
g.__vdRate = rateBuckets;
g.__vdSsv = ssvTransactions;
g.__vdSessions = adSessions;
g.__vdNewDev = newDevicesByIp;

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

// حفظ دوري (كل 10 ثوانٍ إن تغيّر شيء) — يشمل إعدادات الإعلان والأجهزة الجديدة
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
        adCfg: g.__vdAdCfg ?? null,
        newDev: Object.fromEntries(newDevicesByIp),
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
      adCfg?: typeof g.__vdAdCfg;
      newDev?: Record<string, string[]>;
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
    if (parsed.adCfg) g.__vdAdCfg = parsed.adCfg;
    if (parsed.newDev) {
      for (const [k, v] of Object.entries(parsed.newDev)) newDevicesByIp.set(k, v);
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

// ═══════════════ مكافأة الإعلان — ثلاثة مسارات ═══════════════
// 1) SSV (AdMob حقيقي): Google تتحقق من التوقيع → grantSsvReward
//    كل مكافأة مُتحقّقة = إيراد إعلاني فعلي → يتجاوز الفاصل الزمني
//    مع بقاء السقف اليومي ساري الحماية.
// 2) S2S Postback (شبكة إعلانية تدعمه): توقيع HMAC خادمي → نفس
//    مسار SSV (يتجاوز الفاصل، يحترم السقف) — الخيار الأقوى.
// 3) إعلان ويب/Start.io عبر الجلسة: زمن مشاهدة بساعة الخادم +
//    الفاصل + السقف → grantAdReward — المسار الافتراضي للعميل.

function capReached(deviceId: string): boolean {
  return getDevice(deviceId).adCount >= CONFIG.AD_DAILY_CAP;
}

/** منح مكافأة مُتحقّق منها من جهة موثوقة (SSV أو S2S Postback) */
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

/** منح مكافأة الجلسة (مسار العميل) — الفاصل الزمني + السقف */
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

// ═══════════════ إعدادات الإعلانات (لوحة المالك الخادمية) ═══════════════
// الخادم يحدد المزوّد النشط (startio | webview | admob | disabled)
// والعميل يلتزم به — البنية جاهزة لتفعيل AdMob لاحقاً عند النشر
// على متجر رسمي دون أي تغيير في حزمة التطبيق.

export interface AdConfig {
  /** المزوّد النشط — قرار الخادم حصراً */
  provider: AdProviderKind;
  available: boolean;
  durationSec: number;
  /** كود/رابط إعلان الويب — يُعرض في WebView العميل (provider=webview) */
  code: string;
  /** معرّف تطبيق Start.io — ليس سراً؛ يلزم لتهيئة SDK (provider=startio) */
  startioAppId: string;
  source: "admin" | "env" | "none";
}

function clampDuration(sec: number): number {
  return Math.min(120, Math.max(5, Math.round(sec || CONFIG.WEB_AD_DURATION_SEC)));
}

export function getAdConfig(): AdConfig {
  const stored = g.__vdAdCfg ?? null;
  const code = (stored?.code ?? CONFIG.WEB_AD_CODE ?? "").trim();
  const startioAppId = (stored?.startioAppId ?? CONFIG.STARTIO_APP_ID ?? "").trim();
  const durationSec = clampDuration(stored?.durationSec ?? CONFIG.WEB_AD_DURATION_SEC);

  // ترتيب الحسم: إعداد المالك (admin) ← بيئة الخادم (env) ← كشف تلقائي
  const explicit = (stored?.provider ?? CONFIG.AD_PROVIDER_MODE ?? "").trim().toLowerCase();
  let provider: AdProviderKind;
  if ((AD_PROVIDERS as readonly string[]).includes(explicit)) {
    provider = explicit as AdProviderKind;
  } else if (code) {
    // لا مزوّد صريح لكن يوجد كود ويب مُعد → السلوك القديم المتوافق
    provider = "webview";
  } else {
    provider = "disabled";
  }

  const available =
    provider !== "disabled" &&
    (provider !== "webview" || code.length > 0) &&
    (provider !== "startio" || startioAppId.length > 0);

  return {
    provider,
    available,
    durationSec,
    code,
    startioAppId,
    source: available ? (stored?.code ? "admin" : "env") : "none",
  };
}

export function setAdConfig(
  patch: {
    code?: string;
    durationSec?: number;
    provider?: string;
    startioAppId?: string;
  }
): AdConfig {
  const prev: StoredAdConfig =
    g.__vdAdCfg ?? { code: "", durationSec: CONFIG.WEB_AD_DURATION_SEC };
  g.__vdAdCfg = {
    code: (patch.code ?? prev.code ?? "").trim(),
    durationSec: clampDuration(patch.durationSec ?? prev.durationSec ?? CONFIG.WEB_AD_DURATION_SEC),
    provider: patch.provider !== undefined ? patch.provider.trim().toLowerCase() : prev.provider,
    startioAppId:
      patch.startioAppId !== undefined ? patch.startioAppId.trim() : prev.startioAppId,
  };
  markDirty();
  return getAdConfig();
}

// ═══════════════ جلسات مشاهدة الإعلان ═══════════════
// موحّدة لكل المزوّدين (webview + startio): تُنشأ قبل العرض،
// والمكافأة لا تُقبل إلا بعد اكتمال المدة على ساعة الخادم حصراً.

export function createAdSession(deviceId: string, sdkReady = true): {
  ok: boolean;
  sessionId?: string;
  durationSec?: number;
  provider?: AdProviderKind;
  code?: string;
  reason?: string;
} {
  const cfg = getAdConfig();
  if (!cfg.available) {
    return { ok: false, reason: "لا يوجد إعلان متاح حالياً، حاول بعد قليل" };
  }
  // بديل الويب: العميل (provider=startio) أبلغ أن SDK بلا إعلان جاهز بعد
  // نافذة التحضير — يمنح جلسة ويب فقط إن كان كود إعلان ويب مُعداً لديه،
  // وإلا فلا جلسة أصلاً (لا جلسات يتيمة ولا منح بدون إعلان).
  const webFallback = cfg.provider === "startio" && !sdkReady;
  if (webFallback && !cfg.code) {
    return { ok: false, reason: "لا يوجد إعلان متاح حالياً، حاول بعد قليل" };
  }
  const effectiveProvider: AdProviderKind = webFallback ? "webview" : cfg.provider;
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
    granted: false,
  });
  return {
    ok: true,
    sessionId,
    durationSec: cfg.durationSec,
    provider: effectiveProvider,
    // بيانات الإعلان تُسلّم مع الجلسة (وليس مخزنة محلياً في العميل):
    code: effectiveProvider === "webview" ? cfg.code : undefined,
  };
}

export function getAdSession(sessionId: string): AdSession | undefined {
  return adSessions.get(sessionId);
}

/**
 * استهلاك الجلسة عند طلب المكافأة — مدة المشاهدة تُقاس بساعة الخادم حصراً،
 * وهامش ثانيتين فقط لتفاوت الشبكة. إن مُنحت المكافأة مسبقاً (مثلاً عبر
 * S2S Postback) تعيد ok مع alreadyGranted — بلا منح مزدوج أبداً.
 */
export function consumeAdSession(
  sessionId: string,
  deviceId: string
): { ok: boolean; reason?: string; alreadyGranted?: boolean } {
  const s = adSessions.get(sessionId);
  if (!s) return { ok: false, reason: "جلسة الإعلان غير موجودة — أعد المحاولة" };
  if (s.deviceId !== deviceId) return { ok: false, reason: "الجلسة لا تخص هذا الجهاز" };
  if (s.used && s.granted) return { ok: true, alreadyGranted: true };
  if (s.used) return { ok: false, reason: "استُخدمت هذه الجلسة مسبقاً" };
  const elapsedSec = (Date.now() - s.startedAt) / 1000;
  if (elapsedSec + 2 < s.durationSec) {
    return { ok: false, reason: "لم تكتمل مدة مشاهدة الإعلان" };
  }
  s.used = true;
  markDirty();
  return { ok: true };
}

/** تسجيل الجلسة كمُنحت — بعد نجاح المنح بأي مسار */
export function markSessionGranted(sessionId: string): void {
  const s = adSessions.get(sessionId);
  if (s) {
    s.used = true;
    s.granted = true;
    markDirty();
  }
}

// ═══════════════ S2S Postback — توقيع HMAC خادمي ═══════════════
// الخيار الأقوى: شبكة الإعلان تبلغ الخادم بأن المستخدم أكمل فعلاً،
// والمكافأة تُمنح مثل مسار SSV (تتجاوز الفاصل، تحترم السقف اليومي).

function s2sSecret(): string {
  return (CONFIG.AD_S2S_SECRET || CONFIG.ADMIN_TOKEN || "").trim();
}

export function s2sEnabled(): boolean {
  return s2sSecret().length >= 16;
}

export function signS2s(sessionId: string): string {
  return crypto.createHmac("sha256", s2sSecret()).update(sessionId).digest("hex");
}

/** تحقق ثابت-الزمن من توكن postback — يعيد معرّف الجلسة عند الصحة */
export function verifyS2s(token: string): { ok: boolean; sessionId?: string; reason?: string } {
  if (!s2sEnabled()) return { ok: false, reason: "مسار S2S غير مُفعّل" };
  const t = (token ?? "").trim().toLowerCase();
  if (!/^[0-9a-f]{64}$/.test(t)) return { ok: false, reason: "توكن غير صالح" };
  const expected = Buffer.from(t, "hex");
  for (const [sessionId] of adSessions) {
    const candidate = Buffer.from(signS2s(sessionId), "hex");
    if (
      candidate.length === expected.length &&
      crypto.timingSafeEqual(candidate, expected)
    ) {
      const s = adSessions.get(sessionId)!;
      if (Date.now() - s.startedAt > SESSION_TTL_MS) {
        return { ok: false, reason: "انتهت صلاحية الجلسة" };
      }
      return { ok: true, sessionId };
    }
  }
  return { ok: false, reason: "توكن غير صالح أو منتهٍ" };
}

// ═══════════════ حد الأجهزة الجديدة لكل IP يومياً (UTC) ═══════════════
// يقلل التحايل بتزوير X-Device-Id: سقف لعدد الجهازات «غير المعروفة»
// التي تُسجّل من نفس الـ IP في اليوم الواحد. الجهاز المعروف مسبقاً
// لا يُحتسب — الحد يصيب المحاولات الوهمية حصراً.

export function checkNewDevicePerIp(
  ip: string,
  deviceId: string,
  limitPerDay: number
): { ok: boolean; reason?: string } {
  if (!ip || ip === "local") return { ok: true };
  // جهاز معروف مسبقاً — لا قيد
  if (devices.has(deviceId)) return { ok: true };

  const key = `${ip}|${todayUTC()}`;
  let arr = newDevicesByIp.get(key);
  if (!arr) {
    arr = [];
    newDevicesByIp.set(key, arr);
  }
  if (arr.includes(deviceId)) return { ok: true }; // سُجّل اليوم من نفس الـ IP
  if (arr.length >= limitPerDay) {
    return {
      ok: false,
      reason: "عدد كبير من الأجهزة الجديدة من هذه الشبكة اليوم — حاول غداً",
    };
  }
  arr.push(deviceId);
  markDirty();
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

// تنظيف الأجهزة الخاملة (أكبر من 7 أيام) + الجلسات اليتيمة + المعاملات
// القديمة + سجلات الأجهزة الجديدة القديمة — كل ساعة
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
    const today = todayUTC();
    newDevicesByIp.forEach((_, k) => {
      if (!k.endsWith(today)) newDevicesByIp.delete(k);
    });
  }, 60 * 60 * 1000);
  t.unref?.();
  (globalThis as any).__vdSweeper = t;
}
