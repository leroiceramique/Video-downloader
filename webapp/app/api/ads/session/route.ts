// POST /api/ads/session — بدء جلسة مشاهدة إعلان
// موحّدة لكل المزوّدين (startio/webview): تُنشأ الجلسة قبل عرض الإعلان،
// الخادم يسجّل لحظة البدء بساعته، ولن يُقبل طلب المكافأة إلا بعد
// اكتمال المدة على ساعة الخادم حصراً — تسريع ساعة الجهاز أو اعتراض
// الطلبات لا يفيد. الاستجابة تحمل بيانات الإعلان (provider + adHtml)
// من الخادم حصراً — لا شيء مخزّن محلياً في العميل.
import { NextRequest, NextResponse } from "next/server";
import {
  checkNewDevicePerIp,
  createAdSession,
  rateLimit,
  rateLimitPair,
  s2sEnabled,
  signS2s,
} from "@/lib/store";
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

  let body: { deviceId?: string; sdkReady?: boolean };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }
  const deviceId = body.deviceId ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }
  // sdkReady=false = العميل (startio) أبلغ عجز SDK بعد نافذة التحضير —
  // الخادم يمنح بديل الويب فقط إن كان كود إعلان ويب مُعداً لديه
  const sdkReady = body.sdkReady !== false;

  // حد معدل لكل (IP + جهاز) — يمنع فتح جلسات بتزوير الترويسة
  if (!rateLimitPair(ip, deviceId, CONFIG.RATE_LIMIT_ADS_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة" },
      { status: 429 }
    );
  }

  // حد الأجهزة الجديدة لكل IP يومياً — يقلل التحايل بتدوير المعرّف
  // (قبل getDevice حتى لا يُنشأ جهاز وهمي في المخزن)
  const nd = checkNewDevicePerIp(
    ip,
    deviceId,
    CONFIG.RATE_LIMIT_NEW_DEVICES_PER_IP_PER_DAY
  );
  if (!nd.ok) {
    return NextResponse.json({ ok: false, error: nd.reason }, { status: 429 });
  }

  const result = createAdSession(deviceId, sdkReady);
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
    provider: result.provider,
    // بيانات الإعلان من الخادم حصراً (adHtml لمزوّد الويب)
    code: result.code ?? undefined,
    // رابط S2S Postback للشبكة الإعلانية — يُفعّل عند ضبط AD_S2S_SECRET
    s2sUrl:
      s2sEnabled() && result.sessionId
        ? `${req.nextUrl.origin}/api/ads/postback?s2s=${signS2s(result.sessionId)}`
        : undefined,
  });
}
