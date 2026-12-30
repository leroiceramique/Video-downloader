// POST /api/download — بدء تحميل: تحقق المحاولة ← استهلاكها ← إضافة للطابور
// حماية: حد معدل لكل IP ولكل (IP + deviceId) + حد الأجهزة الجديدة لكل IP
// يومياً + Firebase App Check اختياري
import { NextRequest, NextResponse } from "next/server";
import {
  checkNewDevicePerIp,
  consumeAttempt,
  getQuota,
  rateLimit,
  rateLimitPair,
} from "@/lib/store";
import { enqueueJob } from "@/lib/queue";
import { getClientIp, extractUrl, isValidUrl, safeHeight, safeAbr } from "@/lib/utils";
import { verifyAppCheck } from "@/lib/appcheck";
import { CONFIG } from "@/lib/config";

export const dynamic = "force-dynamic";

export async function POST(req: NextRequest) {
  const ip = getClientIp(req);
  if (!rateLimit(`download:${ip}`, CONFIG.RATE_LIMIT_DOWNLOAD_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة" },
      { status: 429 }
    );
  }

  let body: {
    url?: string;
    kind?: "video" | "audio";
    height?: number;
    abr?: number;
    title?: string;
    formatLabel?: string;
    demo?: boolean;
    nowm?: boolean;
    deviceId?: string;
  };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  // استخراج الرابط من أي نص ملصوق (يصلح «رابط غير صالح» مع النسخ المحيط بالنص)
  const url = extractUrl(body.url ?? "");
  const kind = body.kind === "audio" ? "audio" : "video";
  // تصحيح ذاتي: أي جودة غير معروفة تُنقل إلى أقرب قيمة مدعومة بدل رفض الطلب —
  // يمنع أخطاء «جودة غير مدعومة» نهائياً مع بقاء القيم رقمية آمنة
  const height = kind === "video" ? (safeHeight(body.height) ?? 720) : null;
  const abr = kind === "audio" ? (safeAbr(body.abr) ?? 320) : null;
  const deviceId = body.deviceId ?? "";

  if (!isValidUrl(url)) {
    return NextResponse.json({ ok: false, error: "رابط غير صالح" }, { status: 400 });
  }
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }

  // حد معدل إضافي لكل (IP + جهاز) — استنزاف محاولات جهاز معيّن بتزوير
  // الترويسة يصبح محدوداً بالمعدل نفسه
  if (!rateLimitPair(ip, deviceId, CONFIG.RATE_LIMIT_DEVICE_DOWNLOAD_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة" },
      { status: 429 }
    );
  }

  // Firebase App Check — إجباري عند REQUIRE_APP_CHECK=1
  const ac = await verifyAppCheck(req);
  if (!ac.valid) {
    return NextResponse.json(
      { ok: false, error: ac.reason ?? "تحقق التطبيق فشل" },
      { status: 401 }
    );
  }

  // حد الأجهزة الجديدة لكل IP يومياً — قبل استهلاك المحاولة حتى لا يُنشأ
  // جهاز وهمي يستنزف محاولته المجانية اليومية
  const nd = checkNewDevicePerIp(
    ip,
    deviceId,
    CONFIG.RATE_LIMIT_NEW_DEVICES_PER_IP_PER_DAY
  );
  if (!nd.ok) {
    return NextResponse.json({ ok: false, error: nd.reason }, { status: 429 });
  }

  // نظام المحاولات: 1 مجانية يومياً ثم إعلان لكل محاولة
  if (!consumeAttempt(deviceId)) {
    const quota = getQuota(deviceId);
    return NextResponse.json(
      {
        ok: false,
        needAd: true,
        error: "لا توجد محاولات متاحة — شاهد إعلاناً للحصول على محاولة",
        quota,
      },
      { status: 402 }
    );
  }

  const formatLabel =
    kind === "video"
      ? height && height > 0
        ? `${height}p`
        : "أفضل جودة متاحة"
      : `MP3 ${abr}`;
  const result = enqueueJob({
    url,
    kind,
    height,
    abr,
    title: (body.title ?? "تحميل").slice(0, 120),
    formatLabel,
    demo: body.demo === true && CONFIG.DEMO_FALLBACK,
    // بدون علامة مائية — تيك توك عبر tikwm (المسار السريع بلا شعار)
    nowm: body.nowm === true,
    deviceId,
  });

  if (!result.ok || !result.job) {
    // فشل دخول الطابور → استرجاع المحاولة
    const { refundAttempt } = await import("@/lib/store");
    refundAttempt(deviceId);
    return NextResponse.json(
      { ok: false, error: result.reason ?? "تعذر إضافة المهمة" },
      { status: 503 }
    );
  }

  return NextResponse.json({
    ok: true,
    jobId: result.job.id,
    position: result.job.position,
  });
}
