// ═══════════════════════════════════════════════════════════════
// GET/POST /api/ads/postback — S2S Postback من شبكة الإعلانات
//
// الخيار الأقوى للتحقق: بدلاً من الاعتماد على زمن العميل، تبلغ شبكة
// الإعلان الخادم مباشرة بأن المستخدم أكمل الإجراء. يُفعّل المسار عند
// ضبط AD_S2S_SECRET، ويرسل الخادم مع كل جلسة رابطاً موقّعاً:
//   s2sUrl = <base>/api/ads/postback?s2s=<HMAC-SHA256(sessionId)>
// تضعه في إعداد Postback لدى الشبكة (مثل {click_id} في Monetag)،
// وعند استدعائه يتحقق الخادم من التوقيع (ثابت الزمن) ويفحص صلاحية
// الجلسة ثم يمنح المكافأة مثل مسار AdMob SSV: يتجاوز الفاصل الزمني
// مع بقاء السقف اليومي سارياً — وبلا منح مزدوج (idempotent).
// ═══════════════════════════════════════════════════════════════
import { NextRequest, NextResponse } from "next/server";
import {
  getAdSession,
  grantSsvReward,
  markSessionGranted,
  rateLimit,
  verifyS2s,
} from "@/lib/store";
import { getClientIp } from "@/lib/utils";

export const dynamic = "force-dynamic";

async function handle(req: NextRequest): Promise<NextResponse> {
  const ip = getClientIp(req);
  if (!rateLimit(`postback:${ip}`, 60)) {
    return new NextResponse("rate", { status: 429 });
  }

  const token =
    req.nextUrl.searchParams.get("s2s") ??
    req.nextUrl.searchParams.get("click_id") ??
    "";
  const verified = verifyS2s(token);
  if (!verified.ok || !verified.sessionId) {
    return new NextResponse(verified.reason ?? "invalid", { status: 403 });
  }

  const session = getAdSession(verified.sessionId);
  if (!session) {
    return new NextResponse("session not found", { status: 403 });
  }
  // idempotent — الشبكات تعيد المحاولة عند أي ردّ غير 200
  if (session.granted) {
    return new NextResponse("OK", { status: 200 });
  }

  // منح مثل مسار SSV: جهة موثوقة أثبتت الإتمام → يتجاوز الفاصل
  // الزمني، ويبقى السقف اليومي سارياً
  const result = grantSsvReward(session.deviceId);
  if (!result.ok) {
    return new NextResponse(result.reason ?? "cap", { status: 429 });
  }
  markSessionGranted(verified.sessionId);
  return new NextResponse("OK", { status: 200 });
}

export async function GET(req: NextRequest) {
  return handle(req);
}

export async function POST(req: NextRequest) {
  return handle(req);
}
