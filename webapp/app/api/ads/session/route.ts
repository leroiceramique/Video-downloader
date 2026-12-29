// POST /api/ads/session — بدء جلسة مشاهدة إعلان الويب البديل
// تُنشأ الجلسة قبل عرض العدّاد: الخادم يسجّل لحظة البدء بساعته،
// ولن يُقبل طلب المكافأة إلا بعد اكتمال المدة على ساعة الخادم حصراً —
// تسريع ساعة الجهاز أو اعتراض الطلبات لا يفيد.
import { NextRequest, NextResponse } from "next/server";
import { createAdSession, rateLimit, rateLimitPair } from "@/lib/store";
import { getClientIp } from "@/lib/utils";
import { verifyAppCheck } from "@/lib/appcheck";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

export async function POST(req: NextRequest) {
  const ip = getClientIp(req);

  // Firebase App Check — إجباري عند ضبط REQUIRE_APP_CHECK=1،
  // ورفض دائم لأي توكن مقدّم غير صالح
  const ac = await verifyAppCheck(req);
  if (!ac.valid) {
    return NextResponse.json(
      { ok: false, error: ac.reason ?? "تحقق التطبيق فشل" },
      { status: 401 }
    );
  }

  if (!rateLimit(`adssession:${ip}`, 20)) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة" }, { status: 429 });
  }

  let body: { deviceId?: string };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }
  const deviceId = body.deviceId ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }

  // حد معدل لكل (IP + جهاز) — يمنع فتح جلسات بتزوير الترويسة
  if (!rateLimitPair(ip, deviceId, CONFIG.RATE_LIMIT_ADS_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة" },
      { status: 429 }
    );
  }

  const result = createAdSession(deviceId);
  if (!result.ok) {
    // لا إعلان مُعد → 404 · فاصل/سقف → 429
    const isUnavailable = result.reason?.startsWith("لا يوجد إعلان");
    return NextResponse.json(
      { ok: false, error: result.reason },
      { status: isUnavailable ? 404 : 429 }
    );
  }
  return NextResponse.json({
    ok: true,
    sessionId: result.sessionId,
    durationSec: result.durationSec,
  });
}
