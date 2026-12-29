// ═══════════════════════════════════════════════════════════════
// GET/POST /api/admin/ads-config — لوحة المالك الخادمية
// بديل إعدادات المالك داخل التطبيق (المعاين في إشعار الإصلاح #5):
// كود إعلان الويب ومدة العدّاد يُضبطان هنا بمصادقة حقيقية على الخادم
// — لا يوجد أي سر أو بوابة مالك داخل حزمة التطبيق.
//
// الاستخدام:
//   curl -X POST <BASE>/api/admin/ads-config \
//     -H "Authorization: Bearer <ADMIN_TOKEN>" \
//     -H "Content-Type: application/json" \
//     -d '{"code": "<script src=\"...\"></script>", "durationSec": 15}'
// عدّل ADMIN_TOKEN من متغيرات بيئة Render — استخدم رمزاً طويلاً عشوائياً.
// ═══════════════════════════════════════════════════════════════
import { NextRequest, NextResponse } from "next/server";
import { getAdConfig, setAdConfig } from "@/lib/store";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

function authed(req: NextRequest): boolean {
  const token = CONFIG.ADMIN_TOKEN;
  if (!token) return false; // غير مُعد → اللوحة معطّلة تماماً
  const h = req.headers.get("authorization") ?? "";
  return h === `Bearer ${token}`;
}

export async function GET(req: NextRequest) {
  if (!authed(req)) {
    return NextResponse.json(
      { ok: false, error: "غير مصرّح" },
      { status: 403 }
    );
  }
  const cfg = getAdConfig();
  return NextResponse.json({
    ok: true,
    available: cfg.available,
    durationSec: cfg.durationSec,
    codeLength: cfg.code.length,
    source: cfg.source,
  });
}

export async function POST(req: NextRequest) {
  if (!authed(req)) {
    return NextResponse.json(
      { ok: false, error: "غير مصرّح" },
      { status: 403 }
    );
  }
  let body: { code?: string; durationSec?: number };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }
  const code = typeof body.code === "string" ? body.code : "";
  if (code.length > 20_000) {
    return NextResponse.json({ ok: false, error: "الكود أطول من الحد المسموح" }, { status: 400 });
  }
  const durationSec = Number(body.durationSec);
  const cfg = setAdConfig(code, durationSec);
  return NextResponse.json({
    ok: true,
    available: cfg.available,
    durationSec: cfg.durationSec,
    codeLength: cfg.code.length,
    source: cfg.source,
  });
}
