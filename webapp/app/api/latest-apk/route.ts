// GET /api/latest-apk — تسليم ملف أحدث إصدار من تطبيق أندرويد
// المصدر: مخزن التحديث على الخادم (/tmp/apk-ingest/app-latest.apk)
// الذي يملؤه المطور عبر جسر /api/admin/apk-ingest، ويعيد التطبيق
// نفسه ملؤه تلقائياً بعد أي إعادة تشغيل للخادم (الزرع الذاتي).
// خطة بديلة: أجزاء base64 داخل المستودع (apkparts/) إن وُجدت.
import fs from "fs";
import path from "path";
import crypto from "crypto";
import { APP_VERSION } from "@/lib/appVersion";

export const dynamic = "force-dynamic";

const STORE = "/tmp/apk-ingest/app-latest.apk";

function serveStore(): Response | null {
  try {
    if (!fs.existsSync(STORE)) return null;
    const buf = fs.readFileSync(STORE);
    if (buf.length < 100_000) return null;
    const sha = crypto.createHash("sha256").update(buf).digest("hex");
    return new Response(new Uint8Array(buf), {
      headers: {
        "Content-Type": "application/vnd.android.package-archive",
        "Content-Length": String(buf.length),
        "Content-Disposition": `attachment; filename="VideoDownloader-v${APP_VERSION.versionName}.apk"`,
        "X-App-Version": String(APP_VERSION.versionName),
        "X-APK-SHA256": sha,
        "Cache-Control": "no-store",
      },
    });
  } catch {
    return null;
  }
}

function serveParts(dir: string): Response | null {
  let parts: string[] = [];
  try {
    parts = fs
      .readdirSync(dir)
      .filter((f) => f.startsWith("part_") && f.endsWith(".b64"))
      .sort();
  } catch {
    return null;
  }
  if (!parts.length) return null;
  try {
    const b64 = parts
      .map((p) => fs.readFileSync(path.join(dir, p), "utf8").trim())
      .join("")
      .replace(/\s+/g, "");
    const buf = Buffer.from(b64, "base64");
    if (buf.length < 100_000) return null;
    return new Response(new Uint8Array(buf), {
      headers: {
        "Content-Type": "application/vnd.android.package-archive",
        "Content-Length": String(buf.length),
        "Content-Disposition": `attachment; filename="VideoDownloader-v${APP_VERSION.versionName}.apk"`,
        "X-App-Version": String(APP_VERSION.versionName),
        "Cache-Control": "no-store",
      },
    });
  } catch {
    return null;
  }
}

export async function GET() {
  // 1) المخزن الأساسي (ملء تلقائي ذاتياً من التطبيق أو يدوياً من المطور)
  const store = serveStore();
  if (store) return store;
  // 2) خطة بديلة: أجزاء محلية داخل المستودع
  const parts = serveParts(path.join(process.cwd(), "apkparts"));
  if (parts) return parts;
  // 3) لا يوجد ملف — رسالة واضحة والتطبيق سيعيد المحاولة لاحقاً
  return Response.json(
    { ok: false, error: "التحديث غير متوفر حالياً — حاول لاحقاً" },
    { status: 404, headers: { "Cache-Control": "no-store" } }
  );
}
