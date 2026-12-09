// GET /api/file/[id] — تسليم الملف الجاهز للمستخدم
// ═══ إصلاح «فشل حفظ الملف على الجهاز» و«التباس جاري حفظ الملف» ═══
// السلوك القديم كان يحذف الملف فور إغلاق أول اتصال — لكن DownloadManager
// في أندرويد يعيد المحاولة تلقائياً عند انقطاع الشبكة فتجد الملف محذوفاً (404)
// ويظهر للمستخدم «فشل حفظ الملف — أعد المحاولة»، ويبقى الحفظ البديل عالقاً.
// السلوك الجديد:
//   1) الملف يبقى متاحاً حتى ينظّفه المنظّف الدوري (30 دقيقة) — إعادة المحاولة تنجح
//   2) دعم HTTP Range (206 Partial Content) — DownloadManager يستكمل بدل الإعادة من الصفر
//   3) تسليم التكرار مقبول — المهمة تُعلَّم delivered دون رفض الاتصالات التالية
import { NextRequest } from "next/server";
import { getJob } from "@/lib/queue";
import fs from "fs";
import { Readable } from "stream";

export async function GET(
  req: NextRequest,
  { params }: { params: { id: string } }
) {
  const job = getJob(params.id);
  if (!job || !job.filePath || job.status === "failed") {
    return new Response(JSON.stringify({ ok: false, error: "الملف غير جاهز" }), {
      status: 404,
      headers: { "Content-Type": "application/json; charset=utf-8" },
    });
  }
  if (!fs.existsSync(job.filePath)) {
    return new Response(JSON.stringify({ ok: false, error: "انتهت صلاحية الملف — أعد التحميل" }), {
      status: 410,
      headers: { "Content-Type": "application/json; charset=utf-8" },
    });
  }

  const stat = fs.statSync(job.filePath);
  const contentType = job.kind === "video" ? "video/mp4" : "audio/mpeg";
  const fileName = encodeURIComponent(job.fileName ?? `download.${job.kind === "video" ? "mp4" : "mp3"}`);
  const disposition = `attachment; filename*=UTF-8''${fileName}`;
  const baseHeaders: Record<string, string> = {
    "Content-Type": contentType,
    "Content-Disposition": disposition,
    "Accept-Ranges": "bytes",
    "Cache-Control": "no-store",
  };

  // ─── طلب استكمال (Range) — يرسله DownloadManager عند استئناف مقاطع الانقطاع ───
  const range = req.headers.get("range");
  const rangeMatch = range ? /bytes=(\d*)-(\d*)/.exec(range) : null;
  if (rangeMatch) {
    let start = rangeMatch[1] ? parseInt(rangeMatch[1], 10) : 0;
    let end = rangeMatch[2] ? parseInt(rangeMatch[2], 10) : stat.size - 1;
    if (Number.isNaN(start) || start < 0) start = 0;
    if (Number.isNaN(end) || end >= stat.size) end = stat.size - 1;
    if (start > end || start >= stat.size) {
      return new Response(null, {
        status: 416,
        headers: { "Content-Range": `bytes */${stat.size}` },
      });
    }
    job.status = "delivered";
    const nodeStream = fs.createReadStream(job.filePath, { start, end });
    const webStream = Readable.toWeb(nodeStream) as unknown as ReadableStream;
    return new Response(webStream, {
      status: 206,
      headers: {
        ...baseHeaders,
        "Content-Length": String(end - start + 1),
        "Content-Range": `bytes ${start}-${end}/${stat.size}`,
      },
    });
  }

  // ─── التسليم الكامل — بدون حذف: إعادة المحاولة والاستكمال والحفظ البديل يعملان ───
  job.status = "delivered";
  const nodeStream = fs.createReadStream(job.filePath);
  const webStream = Readable.toWeb(nodeStream) as unknown as ReadableStream;
  return new Response(webStream, {
    headers: {
      ...baseHeaders,
      "Content-Length": String(stat.size),
    },
  });
}
