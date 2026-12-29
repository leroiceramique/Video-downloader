// GET /api/quota?deviceId=... — حالة محاولات الجهاز (حقيقة الخادم حصراً)
// حماية: حد معدل لكل IP ولكل (IP + deviceId) + حد الأجهزة الجديدة لكل IP
// يومياً + Firebase App Check اختياري. الحقول المُعادَة
// (adsWatchedToday/secondsUntilNextAd) هي المصدر الوحيد الذي تعتمده
// الواجهة — العدادات المحلية أُزيلت من التطبيق نهائياً.
import { NextRequest, NextResponse } from "next/server";
import {
  checkNewDevicePerIp,
  getQuota,
  rateLimit,
  rateLimitPair,
} from "@/lib/store";
import { getClientIp } from "@/lib/utils";
import { verifyAppCheck } from "@/lib/appcheck";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

export async function GET(req: NextRequest) {
  const ip = getClientIp(req);
  const deviceId = req.nextUrl.searchParams.get("deviceId") ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }

  // حد معدل مزدوج — يمنع مراقبة/استنزاف الأجهزة بتزوير الترويسة
  if (
    !rateLimit(`quota:${ip}`, CONFIG.RATE_LIMIT_QUOTA_PER_MIN) ||
    !rateLimitPair(ip, deviceId, CONFIG.RATE_LIMIT_QUOTA_PER_MIN)
  ) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة — انتظر دقيقة" }, { status: 429 });
  }

  const ac = await verifyAppCheck(req);
  if (!ac.valid) {
    return NextResponse.json(
      { ok: false, error: ac.reason ?? "تحقق التطبيق فشل" },
      { status: 401 }
    );
  }

  // حد الأجهزة الجديدة لكل IP يومياً — قبل getQuota حتى لا يُنشأ جهاز وهمي
  const nd = checkNewDevicePerIp(
    ip,
    deviceId,
    CONFIG.RATE_LIMIT_NEW_DEVICES_PER_IP_PER_DAY
  );
  if (!nd.ok) {
    return NextResponse.json({ ok: false, error: nd.reason }, { status: 429 });
  }

  const quota = getQuota(deviceId);
  return NextResponse.json({ ok: true, quota });
}
