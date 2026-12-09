// GET /api/latest-apk — تسليم ملف أحدث إصدار من تطبيق أندرويد
// ملف الـ APK مخزّن في مجلد apkparts/ كأجزاء نصية base64 بالترتيب
// part_00.b64 … part_NN.b64 — نجمعها ونفك الترميز ونرسل الملف كاملاً
// (استخدم scripts/split_apk_b64.py لتوليد الأجزاء من ملف APK جديد)
import fs from "fs";
import path from "path";
import { APP_VERSION } from "@/lib/appVersion";

export const dynamic = "force-dynamic";

export async function GET() {
  const dir = path.join(process.cwd(), "apkparts");
  let parts: string[] = [];
  try {
    parts = fs
      .readdirSync(dir)
      .filter((f) => f.startsWith("part_") && f.endsWith(".b64"))
      .sort();
  } catch {
    parts = [];
  }
  if (!parts.length) {
    return new Response(
      JSON.stringify({ ok: false, error: "التحديث غير متوفر حالياً — حاول لاحقاً" }),
      { status: 404, headers: { "Content-Type": "application/json; charset=utf-8" } }
    );
  }

  try {
    const b64 = parts
      .map((p) => fs.readFileSync(path.join(dir, p), "utf8").trim())
      .join("")
      .replace(/\s+/g, "");
    const buf = Buffer.from(b64, "base64");
    if (buf.length < 100_000) {
      // ملف تالف/غير مكتمل — لا نسلّم APK غير سليم
      return new Response(
        JSON.stringify({ ok: false, error: "ملف التحديث غير مكتمل — حاول لاحقاً" }),
        { status: 500, headers: { "Content-Type": "application/json; charset=utf-8" } }
      );
    }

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
    return new Response(
      JSON.stringify({ ok: false, error: "تعذر تجهيز ملف التحديث — حاول لاحقاً" }),
      { status: 500, headers: { "Content-Type": "application/json; charset=utf-8" } }
    );
  }
}
