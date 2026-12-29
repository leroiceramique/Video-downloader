// ═══════════════════════════════════════════════════════════════
// GET/POST /api/admin/ads-config — لوحة المالك الخادمية
// التحكم الكامل بالإعلانات من هنا دون إعادة نشر:
//   provider       → startio | webview | admob | disabled
//   code           → كود/رابط إعلان الويب (Adsterra/Monetag)
//   durationSec    → مدة العدّاد (5..120 ثانية)
//   startioAppId   → معرّف تطبيق Start.io (يُهيّأ به SDK في العميل)
// الاستخدام:
//   curl -X POST <BASE>/api/admin/ads-config \
//     -H "Authorization: Bearer <ADMIN_TOKEN>" \
//     -H "Content-Type: application/json" \
//     -d '{"provider": "startio", "startioAppId": "205489527"}'
// عدّل ADMIN_TOKEN من متغيرات بيئة Render — استخدم رمزاً طويلاً عشوائياً.
// ═══════════════════════════════════════════════════════════════
import { NextRequest, NextResponse } from "next/server";
import { AD_PROVIDERS, getAdConfig, setAdConfig } from "@/lib/store";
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
    provider: cfg.provider,
    available: cfg.available,
    durationSec: cfg.durationSec,
    codeLength: cfg.code.length,
    startioAppIdPresent: cfg.startioAppId.length > 0,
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
  let body: {
    code?: string;
    durationSec?: number;
    provider?: string;
    startioAppId?: string;
  };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  const code = typeof body.code === "string" ? body.code : "";
  if (code.length > 20_000) {
    return NextResponse.json({ ok: false, error: "الكود أطول من الحد المسموح" }, { status: 400 });
  }

  // مزوّد اختياري — قيمة فارغة تعيد الكشف التلقائي (كود مُعد → webview)
  let provider: string | undefined;
  if (body.provider !== undefined) {
    provider = String(body.provider).trim().toLowerCase();
    if (!(AD_PROVIDERS as readonly string[]).includes(provider)) {
      return NextResponse.json(
        { ok: false, error: "مزوّد غير صالح — المقبول: startio | webview | admob | disabled" },
        { status: 400 }
      );
    }
  }

  let startioAppId: string | undefined;
  if (body.startioAppId !== undefined) {
    startioAppId = String(body.startioAppId).trim();
    if (startioAppId.length > 128) {
      return NextResponse.json(
        { ok: false, error: "معرّف Start.io أطول من الحد المسموح" },
        { status: 400 }
      );
    }
  }

  const cfg = setAdConfig({
    code,
    durationSec: Number(body.durationSec),
    provider,
    startioAppId,
  });
  return NextResponse.json({
    ok: true,
    provider: cfg.provider,
    available: cfg.available,
    durationSec: cfg.durationSec,
    codeLength: cfg.code.length,
    startioAppIdPresent: cfg.startioAppId.length > 0,
    source: cfg.source,
  });
}
