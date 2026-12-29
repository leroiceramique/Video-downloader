// ═══════════════════════════════════════════════════════════════
// POST /api/ad-reward — منح محاولة بعد إتمام مشاهدة إعلان
//
// المسارات الآمنة للمنح:
//   1) AdMob الحقيقي → خوادم Google تستدعي GET /api/admob/ssv تلقائياً
//      بعد التحقق من التوقيع الرقمي — العميل لا يستدعي هذه النقطة في هذا المسار.
//   2) S2S Postback من الشبكة → GET /api/ads/postback — مُنحت مباشرة،
//      وهنا يعاد ok بدون منح مزدوج (idempotent).
//   3) إعلان الويب / Start.io → هذه النقطة، وتتطلب:
//        a) جلسة مسبقة من POST /api/ads/session (خادمها هو من أنشأها)
//        b) زمن مشاهدة مقاس بساعة الخادم ≥ مدة الإعلان
//        c) الفاصل الزمني (20 ث) + السقف اليومي (20) على الخادم
//   لا جلسة = لا منح — العدّاد المحايد الفارغ لا يمنح شيئاً أبداً.
// ═══════════════════════════════════════════════════════════════
import { NextRequest, NextResponse } from "next/server";
import {
  consumeAdSession,
  getQuota,
  grantAdReward,
  markSessionGranted,
  rateLimit,
  rateLimitPair,
} from "@/lib/store";
import { getClientIp } from "@/lib/utils";
import { verifyAppCheck } from "@/lib/appcheck";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

export async function POST(req: NextRequest) {
  const ip = getClientIp(req);

  const ac = await verifyAppCheck(req);
  if (!ac.valid) {
    return NextResponse.json(
      { ok: false, error: ac.reason ?? "تحقق التطبيق فشل" },
      { status: 401 }
    );
  }

  if (!rateLimit(`adreward:${ip}`, 20)) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة" }, { status: 429 });
  }

  let body: { deviceId?: string; sessionId?: string };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  const deviceId = body.deviceId ?? "";
  const sessionId = body.sessionId ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }
  if (!sessionId || sessionId.length > 64 || !/^[\w-]+$/.test(sessionId)) {
    return NextResponse.json(
      { ok: false, error: "جلسة الإعلان مفقودة — أعد المشاهدة من التطبيق" },
      { status: 400 }
    );
  }

  // حد معدل لكل (IP + جهاز) — يمنع استنزاف المحاولات بتزوير الترويسة
  if (!rateLimitPair(ip, deviceId, CONFIG.RATE_LIMIT_ADS_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة" },
      { status: 429 }
    );
  }

  // 1) التحقق من الجلسة — زمن المشاهدة بساعة الخادم حصراً
  // (إن مُنحت مسبقاً عبر S2S Postback يعيد alreadyGranted بلا منح مزدوج)
  const session = consumeAdSession(sessionId, deviceId);
  if (!session.ok) {
    return NextResponse.json(
      { ok: false, error: session.reason, quota: getQuota(deviceId) },
      { status: 403 }
    );
  }

  if (session.alreadyGranted) {
    return NextResponse.json({ ok: true, quota: getQuota(deviceId), alreadyGranted: true });
  }

  // 2) الفاصل الزمني والسقف اليومي — قرار الخادم وحده
  const result = grantAdReward(deviceId);
  if (!result.ok) {
    return NextResponse.json(
      { ok: false, error: result.reason, quota: result.quota },
      { status: 429 }
    );
  }
  // 3) تسجيل الجلسة كمُنحت — حماية من إعادة المطالبة
  markSessionGranted(sessionId);
  return NextResponse.json({ ok: true, quota: result.quota });
}
