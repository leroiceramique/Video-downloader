// GET /api/ads/config — إعدادات إعلان الويب البديل من الخادم
// العميل (التطبيق أو صفحة الويب) يسحب الإعداد من هنا دائماً —
// لا إعلان مُعد على الخادم = لا مكافأة إطلاقاً (لا عدّاد محايد يمنح شيئاً)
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
    durationSec: cfg.durationSec,
    // كود الشبكة الإعلانية (وسم script/iframe أو رابط مباشر) — ليس سراً؛
    // الهدف منه العرض العلني داخل مساحة الإعلان
    code: cfg.code,
    dailyCap: CONFIG.AD_DAILY_CAP,
  });
}
