// ═══════════════════════════════════════════════════════════════
// التحقق من توقيع AdMob SSV — جلب المفاتيح العامة الرسمية من Google
// وتخزينها مؤقتاً، ثم التحقق من التواقيع (RSA القديمة + ECDSA الجديدة)
// المرجع الرسمي:
//   https://developers.google.com/admob/android/ssv
// المفاتيح:
//   RSA legacy : https://www.gstatic.com/admob/reward/verifier_keys.json
//   ECDSA v2   : https://www.gstatic.com/admob/reward/verifier_keys_v2.json
// ═══════════════════════════════════════════════════════════════
import crypto from "crypto";

const LEGACY_KEYS_URL = "https://www.gstatic.com/admob/reward/verifier_keys.json";
const V2_KEYS_URL = "https://www.gstatic.com/admob/reward/verifier_keys_v2.json";
const REFRESH_MS = 24 * 60 * 60 * 1000; // تحديث يومي للمفاتيح

interface CachedKey {
  publicKey: crypto.KeyObject;
  algorithm: "rsa" | "ecdsa";
}

const g = globalThis as unknown as {
  __vdAdmobKeys?: Map<string, CachedKey>;
  __vdAdmobKeysAt?: number;
};

function keyMap(): Map<string, CachedKey> {
  if (!g.__vdAdmobKeys) g.__vdAdmobKeys = new Map();
  return g.__vdAdmobKeys;
}

/** جلب المفتاحين العامّين — المفتاح DER بصيغة SPKI يُحوّل إلى KeyObject */
async function fetchKeys(): Promise<void> {
  const fresh = new Map<string, CachedKey>();
  const sources: Array<[string, "rsa" | "ecdsa"]> = [
    [LEGACY_KEYS_URL, "rsa"],
    [V2_KEYS_URL, "ecdsa"],
  ];
  for (const [url, fallbackAlgo] of sources) {
    try {
      const res = await fetch(url, { signal: AbortSignal.timeout(8000) });
      if (!res.ok) continue;
      const data = (await res.json()) as {
        keys?: Array<{ key?: string; key_id?: string; algorithm?: string }>;
      };
      for (const k of data.keys ?? []) {
        if (!k.key || !k.key_id) continue;
        try {
          fresh.set(k.key_id, {
            publicKey: crypto.createPublicKey({
              key: Buffer.from(k.key, "base64"),
              format: "der",
              type: "spki",
            }),
            algorithm:
              k.algorithm === "ecdsa" ? "ecdsa" : k.algorithm === "rsa" ? "rsa" : fallbackAlgo,
          });
        } catch {}
      }
    } catch {}
  }
  if (fresh.size > 0) {
    g.__vdAdmobKeys = fresh;
    g.__vdAdmobKeysAt = Date.now();
  }
}

async function ensureAdmobKeys(): Promise<void> {
  const fresh =
    g.__vdAdmobKeysAt != null && Date.now() - g.__vdAdmobKeysAt < REFRESH_MS;
  if (!fresh || keyMap().size === 0) await fetchKeys();
}

/** البحث عن المفتاح حسب key_id — مع تحديث إجباري إن لم يُعرف (تدوير مفاتيح Google) */
async function findKey(keyId: string): Promise<CachedKey | null> {
  await ensureAdmobKeys();
  const found = keyMap().get(keyId);
  if (found) return found;
  await fetchKeys(); // فرض التحديث — قد يكون key_id جديداً
  return keyMap().get(keyId) ?? null;
}

/**
 * بناء الرسالة الموقّعة كما توثّق Google حرفياً:
 * باراميترات الاستعلام الخام بترتيب وصولها (بقيمها المشفّرة URL كما هي)،
 * مع حذف signature وkey_id، موصولة بعلامة &.
 */
export function ssvMessage(rawQuery: string): string {
  return rawQuery
    .split("&")
    .filter((p) => {
      const name = p.split("=", 1)[0];
      return name !== "signature" && name !== "key_id";
    })
    .join("&");
}

/** التحقق من التوقيع الرقمي لاستدعاء SSV */
export async function verifySsvSignature(
  rawQuery: string,
  keyId: string,
  signatureB64: string
): Promise<boolean> {
  const key = await findKey(keyId);
  if (!key) return false;
  const message = ssvMessage(rawQuery);
  if (!message) return false;
  const data = Buffer.from(message, "utf8");
  let sig: Buffer;
  try {
    sig = Buffer.from(signatureB64, "base64");
  } catch {
    return false;
  }
  // ECDSA: تواقيع raw r||s بطول 64 بايت بالضبط — أي طول آخر = DER.
  // ملاحظة: محاولة DER على توقيع خام تُعيد false دون استثناء، لذا
  // يُختار التنسيق من الطول بدل التسلسل.
  if (key.algorithm === "ecdsa") {
    if (sig.length === 64) {
      try {
        return crypto.verify(
          "sha256",
          data,
          { key: key.publicKey, dsaEncoding: "ieee-p1363" },
          sig
        );
      } catch {
        return false;
      }
    }
  }
  try {
    return crypto.verify("sha256", data, key.publicKey, sig);
  } catch {
    return false;
  }
}
