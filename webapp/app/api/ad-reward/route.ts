// POST /api/ad-reward — منح محاولة بعد إتمام مشاهدة الإعلان
// حماية: فاصل زمني أدنى بين المكافآت + سقف يومي + تحقق جانب الخادم
// عند ربط شبكة إعلانات حقيقية (Adsterra/PropellerAds) أضف تحقق الإكمال من
// الاستدعاء الخلفي (Postback) للشبكة هنا قبل منح المكافأة.
import { NextRequest, NextResponse } from "next/server";
import { grantAdReward } from "@/lib/store";
import { getClientIp } from "@/lib/utils";
import { rateLimit } from "@/lib/store";
import { CONFIG } from "@/lib/config";

export async function POST(req: NextRequest) {
  const ip = getClientIp(req);
  if (!rateLimit(`adreward:${ip}`, 10)) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة" }, { status: 429 });
  }

  let body: { deviceId?: string; adToken?: string };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  const deviceId = body.deviceId ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }

  // ─── نقطة الربط المستقبلية للإعلانات الحقيقية ───
  // عندما تكون CONFIG.ADS.PROVIDER معينة، تحقق من adToken عبر
  // Postback/S2S callback لشبكة الإعلانات قبل المنح.
  // حالياً (إعلان تجريبي) يُمنح بعد اكتمال العداد في الواجهة.

  const result = grantAdReward(deviceId);
  if (!result.ok) {
    return NextResponse.json(
      { ok: false, error: result.reason, quota: result.quota },
      { status: 429 }
    );
  }
  return NextResponse.json({ ok: true, quota: result.quota });
}
