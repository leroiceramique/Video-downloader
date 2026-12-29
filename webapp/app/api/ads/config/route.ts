// GET /api/ads/config — إعدادات الإعلانات من الخادم
// العميل (التطبيق أو صفحة الويب) يسحب الإعداد من هنا دائماً:
// المزوّد النشط (startio/webview/admob/disabled) + كود إعلان الويب
// + معرّف Start.io. لا إعلان مُعد على الخادم = لا مكافأة إطلاقاً
// (لا عدّاد محايد يمنح شيئاً).
import { NextRequest, NextResponse } from "next/server";
import { getAdConfig, rateLimit } from "@/lib/store";
import { getClientIp } from "@/lib/utils";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

export async function GET(req: NextRequest) {
  const ip = getClientIp(req);
  if (!rateLimit(`adsconfig:${ip}`, 60)) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة" }, { status: 429 });
  }
  const cfg = getAdConfig();
  return NextResponse.json({
    ok: true,
    available: cfg.available,
    // المزوّد النشط — قرار الخادم يلتزم به التطبيق
    provider: cfg.provider,
    durationSec: cfg.durationSec,
    // كود الشبكة الإعلانية (وسم script/iframe أو رابط مباشر) — ليس سراً؛
    // الهدف منه العرض العلني داخل مساحة الإعلان
    code: cfg.code,
    // معرّف تطبيق Start.io — ليس سراً (يُضمن في APK عادة)؛ إدارته من
    // الخادم تتيح تبديله دون إعادة بناء التطبيق
    startioAppId: cfg.startioAppId || undefined,
    dailyCap: CONFIG.AD_DAILY_CAP,
  });
}
