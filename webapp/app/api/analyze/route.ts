// POST /api/analyze — تحليل رابط الفيديو واستخراج الجودات المتاحة
import { NextRequest, NextResponse } from "next/server";
import { CONFIG } from "@/lib/config";
import { analyzeUrl } from "@/lib/ytdlp";
import { demoInfo } from "@/lib/demo";
import { getClientIp, extractUrl, isValidUrl, detectPlatform } from "@/lib/utils";
import { rateLimit } from "@/lib/store";

const g = globalThis as unknown as {
  __vdAnalyzeCache?: Map<string, { at: number; data: any }>;
};
const cache: Map<string, { at: number; data: any }> =
  g.__vdAnalyzeCache ?? new Map();
g.__vdAnalyzeCache = cache;

export async function POST(req: NextRequest) {
  const ip = getClientIp(req);
  if (!rateLimit(`analyze:${ip}`, CONFIG.RATE_LIMIT_ANALYZE_PER_MIN)) {
    return NextResponse.json(
      { ok: false, error: "طلبات كثيرة — انتظر دقيقة ثم أعد المحاولة" },
      { status: 429 }
    );
  }

  let body: { url?: string };
  try {
    body = await req.json();
  } catch {
    return NextResponse.json({ ok: false, error: "طلب غير صالح" }, { status: 400 });
  }

  // استخراج الرابط من أي نص ملصوق (يصلح «رابط غير صالح» مع النسخ المحيط بالنص)
  const url = extractUrl(body.url ?? "");
  if (!isValidUrl(url)) {
    return NextResponse.json(
      { ok: false, error: "أدخل رابطاً صحيحاً يبدأ بـ http أو https" },
      { status: 400 }
    );
  }

  // التحقق من التخزين المؤقت
  const cached = cache.get(url);
  if (cached && Date.now() - cached.at < CONFIG.ANALYZE_CACHE_TTL_SEC * 1000) {
    return NextResponse.json({ ok: true, ...cached.data, cached: true });
  }

  try {
    const info = await analyzeUrl(url);
    info.platform = detectPlatform(url);
    if (info.isLive) {
      return NextResponse.json(
        { ok: false, error: "لا يمكن تحميل البث المباشر" },
        { status: 400 }
      );
    }
    // صيغ فارغة (مثل بعض روابط فيسبوك) → خطأ واضح بدل نجاح فارغ يربك التطبيقات
    if (!info.formats.length) {
      return NextResponse.json(
        {
          ok: false,
          error:
            "لم تُرجع المنصة أي صيغة قابلة للتحميل لهذا الرابط — غالباً المحتوى يتطلب تسجيل دخول. جرّب رابطاً آخر أو أعد المحاولة لاحقاً",
        },
        { status: 422 }
      );
    }
    const data = { video: info, demo: false };
    cache.set(url, { at: Date.now(), data });
    return NextResponse.json({ ok: true, ...data, cached: false });
  } catch (e) {
    const msg = e instanceof Error ? e.message : String(e);
    if (CONFIG.DEMO_FALLBACK) {
      // بيئة التطوير: عرض نموذج توضيحي مع بيان السبب الحقيقي
      const info = demoInfo(url);
      info.platform = detectPlatform(url);
      return NextResponse.json({
        ok: true,
        video: info,
        demo: true,
        demoReason: msg,
        cached: false,
      });
    }
    return NextResponse.json({ ok: false, error: msg }, { status: 422 });
  }
}
