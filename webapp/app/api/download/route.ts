// POST /api/download — بدء تحميل: تحقق المحاولة ← استهلاكها ← إضافة للطابور
import { NextRequest, NextResponse } from "next/server";
import { CONFIG } from "@/lib/config";
import { consumeAttempt, getQuota, rateLimit } from "@/lib/store";
import { enqueueJob } from "@/lib/queue";
import { getClientIp, isValidUrl, safeHeight, safeAbr } from "@/lib/utils";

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
    deviceId?: string;
  };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  const url = (body.url ?? "").trim();
  const kind = body.kind === "audio" ? "audio" : "video";
  const height = kind === "video" ? safeHeight(body.height) : null;
  const abr = kind === "audio" ? safeAbr(body.abr) : null;
  const deviceId = body.deviceId ?? "";

  if (!isValidUrl(url)) {
    return NextResponse.json({ ok: false, error: "رابط غير صالح" }, { status: 400 });
  }
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }
  if (kind === "video" && !height) {
    return NextResponse.json({ ok: false, error: "جودة غير مدعومة" }, { status: 400 });
  }
  if (kind === "audio" && !abr) {
    return NextResponse.json({ ok: false, error: "معدل بت غير مدعوم" }, { status: 400 });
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
    kind === "video" ? `${height}p` : `MP3 ${abr}`;
  const result = enqueueJob({
    url,
    kind,
    height,
    abr,
    title: (body.title ?? "تحميل").slice(0, 120),
    formatLabel,
    demo: body.demo === true && CONFIG.DEMO_FALLBACK,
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
