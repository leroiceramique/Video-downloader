// ═══════════════════════════════════════════════════════════════
// جسر نشر التحديث — يستقبل ملف الـ APK الجديد (من بيئة التطوير أو
// من التطبيق نفسه عبر «الزرع الذاتي») ويخزنه ليُسلَّم عبر /api/latest-apk
// ─── الأمان ───
// لا يوجد سر في المستودع: الملف يُقبل فقط إذا تطابق SHA-256 الخاص به
// تماماً مع القيمة الملتزمة في apk/APK_SHA256.txt (التزام تشفيري عام —
// لا يمكن لأحد تزوير محتوى يطابق البصمة إلا باحتمال اصطدام SHA-256)
// ─── الاستخدام لنشر إصدار جديد ───
//  1) حدّث apk/APK_SHA256.txt ببصمة APK الجديد (sha256sum)
//  2) POST الملف:  curl --data-binary @app.apk <BASE>/api/admin/apk-ingest
// ═══════════════════════════════════════════════════════════════
import crypto from "crypto";
import fs from "fs";
import path from "path";

export const dynamic = "force-dynamic";

const STORE_DIR = "/tmp/apk-ingest";
const STORE = `${STORE_DIR}/app-latest.apk`;

function expectedSha(): string | null {
  try {
    const file = path.join(process.cwd(), "apk", "APK_SHA256.txt");
    return fs.readFileSync(file, "utf8").trim().toLowerCase();
  } catch {
    return null;
  }
}

export async function POST(req: Request) {
  const expected = expectedSha();
  if (!expected) {
    return Response.json(
      { ok: false, error: "لا توجد بصمة APK ملتزمة في المستودع" },
      { status: 404 }
    );
  }
  try {
    const buf = Buffer.from(await req.arrayBuffer());
    if (buf.length < 100_000 || buf.length > 100_000_000) {
      return Response.json({ ok: false, error: "حجم الملف غير منطقي" }, { status: 400 });
    }
    const sha = crypto.createHash("sha256").update(buf).digest("hex");
    if (sha !== expected) {
      return Response.json(
        { ok: false, error: "بصمة الملف لا تطابق الالتزام — الرفض للأمان", sha },
        { status: 403 }
      );
    }
    fs.mkdirSync(STORE_DIR, { recursive: true });
    fs.writeFileSync(STORE, buf);
    return Response.json({ ok: true, size: buf.length, sha });
  } catch (e) {
    return Response.json(
      { ok: false, error: e instanceof Error ? e.message : "فشل الاستقبال" },
      { status: 500 }
    );
  }
}

/** حالة المخزن — يستخدمها التطبيق ليعرف إن كان الـ APK متاحاً (الزرع الذاتي) */
export async function GET() {
  const expected = expectedSha();
  try {
    if (!fs.existsSync(STORE)) {
      return Response.json({ ok: true, exists: false });
    }
    const buf = fs.readFileSync(STORE);
    const sha = crypto.createHash("sha256").update(buf).digest("hex");
    return Response.json({
      ok: true,
      exists: true,
      size: buf.length,
      sha,
      // بصمة الملف المخزّن — إن غيّر المطور الالتزام يصبح المخزن قديماً
      matchesCommitment: expected ? sha === expected : false,
    });
  } catch (e) {
    return Response.json(
      { ok: false, exists: false, error: e instanceof Error ? e.message : "فشل الفحص" },
      { status: 500 }
    );
  }
}
