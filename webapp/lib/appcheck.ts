// ═══════════════════════════════════════════════════════════════
// التحقق من توكن Firebase App Check على الخادم
// يُفعّل عبر متغيرات البيئة (اختياري حتى تجهيز مشروع Firebase):
//   REQUIRE_APP_CHECK=1
//   FIREBASE_PROJECT_ID=……
//   FIREBASE_PROJECT_NUMBER=……
// التوكن يُرسل من التطبيق في ترويسة X-AppCheck-Token — ES256 JWT
// والمفاتيح العامة من:
//   https://firebaseappcheck.googleapis.com/v1beta/jwks
// المرجع الرسمي:
//   https://firebase.google.com/docs/app-check/verify-app-check-tokens
// ═══════════════════════════════════════════════════════════════
import crypto from "crypto";
import type { NextRequest } from "next/server";

const JWKS_URL = "https://firebaseappcheck.googleapis.com/v1beta/jwks";
const ISSUER_BASE = "https://firebaseappcheck.googleapis.com/";
const CLOCK_SKEW_SEC = 30;

export interface AppCheckResult {
  /** هل التحقق إجباري على هذا الطلب؟ (REQUIRE_APP_CHECK=1) */
  required: boolean;
  /** هل يُسمح بالمرور؟ */
  valid: boolean;
  reason?: string;
}

const g = globalThis as unknown as {
  __vdJwks?: { at: number; keys: Map<string, crypto.KeyObject> };
};

function projectId(): string {
  return process.env.FIREBASE_PROJECT_ID || "";
}
function projectNumber(): string {
  return process.env.FIREBASE_PROJECT_NUMBER || "";
}
export function appCheckConfigured(): boolean {
  return Boolean(projectId() && projectNumber());
}
function isRequired(): boolean {
  return process.env.REQUIRE_APP_CHECK === "1" && appCheckConfigured();
}

function b64url(s: string): Buffer {
  return Buffer.from(s, "base64url");
}

async function jwks(): Promise<Map<string, crypto.KeyObject>> {
  const cached = g.__vdJwks;
  if (cached && Date.now() - cached.at < 60 * 60 * 1000 && cached.keys.size > 0) {
    return cached.keys;
  }
  const keys = new Map<string, crypto.KeyObject>();
  try {
    const res = await fetch(JWKS_URL, { signal: AbortSignal.timeout(8000) });
    if (res.ok) {
      const data = (await res.json()) as { keys?: Array<Record<string, unknown>> };
      for (const jwk of data.keys ?? []) {
        try {
          keys.set(
            String(jwk.kid ?? ""),
            crypto.createPublicKey({ key: jwk as crypto.JsonWebKey, format: "jwk" })
          );
        } catch {}
      }
    }
  } catch {}
  if (keys.size > 0) g.__vdJwks = { at: Date.now(), keys };
  return keys;
}

/** التحقق الكامل من التوكن: التوقيع + الجمهور + المصدر + الصلاحية */
export async function verifyAppCheckToken(
  token: string
): Promise<{ valid: boolean; reason?: string }> {
  if (!appCheckConfigured()) {
    return { valid: false, reason: "App Check غير مُعد على الخادم" };
  }
  const parts = token.split(".");
  if (parts.length !== 3) return { valid: false, reason: "توكن غير صالح" };
  const [h, p, s] = parts;

  let header: Record<string, unknown>;
  let payload: Record<string, unknown>;
  try {
    header = JSON.parse(b64url(h).toString("utf8"));
    payload = JSON.parse(b64url(p).toString("utf8"));
  } catch {
    return { valid: false, reason: "توكن غير صالح" };
  }
  if (header.alg !== "ES256" || !header.kid) {
    return { valid: false, reason: "خوارزمية التوكن غير مدعومة" };
  }
  const keys = await jwks();
  const key = keys.get(String(header.kid));
  if (!key) return { valid: false, reason: "مفتاح التوقيع غير معروف" };

  const now = Math.floor(Date.now() / 1000);
  const exp = Number(payload.exp ?? 0);
  const iat = Number(payload.iat ?? 0);
  if (!exp || exp < now - CLOCK_SKEW_SEC) return { valid: false, reason: "التوكن منتهي الصلاحية" };
  if (iat > now + 300) return { valid: false, reason: "توكن بتاريخ مستقبلي" };

  let ok = false;
  try {
    ok = crypto.verify(
      "sha256",
      Buffer.from(`${h}.${p}`, "utf8"),
      { key, dsaEncoding: "ieee-p1363" },
      b64url(s)
    );
  } catch {}
  if (!ok) {
    try {
      ok = crypto.verify("sha256", Buffer.from(`${h}.${p}`, "utf8"), key, b64url(s));
    } catch {}
  }
  if (!ok) return { valid: false, reason: "التوقيع غير صحيح" };

  const aud = String(payload.aud ?? "");
  const iss = String(payload.iss ?? "");
  const sub = String(payload.sub ?? "");
  if (aud !== projectId()) return { valid: false, reason: "جمهور التوكن غير مطابق" };
  if (iss !== ISSUER_BASE + projectNumber()) return { valid: false, reason: "مصدر التوكن غير مطابق" };
  if (!sub) return { valid: false, reason: "معرّف التطبيق مفقود من التوكن" };
  return { valid: true };
}

/**
 * نقطة الدخول الموحّدة لبداية كل مسار محمي:
 * - لا توكن + غير إجباري  → مرور (الوضع الحالي قبل تجهيز Firebase)
 * - توكن مقدّم وغير صالح → رفض دائماً (fail-closed حتى لو التحقق غير إجباري)
 * - لا توكن + إجباري      → رفض
 */
export async function verifyAppCheck(req: NextRequest): Promise<AppCheckResult> {
  const token = (req.headers.get("x-appcheck-token") ?? "").trim();
  if (!token) {
    return { required: isRequired(), valid: !isRequired() };
  }
  const res = await verifyAppCheckToken(token);
  return { required: isRequired(), valid: res.valid, reason: res.reason };
}
