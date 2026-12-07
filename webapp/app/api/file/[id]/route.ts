// GET /api/file/[id] — تسليم الملف الجاهز للمستخدم ثم حذفه من الخادم
import { NextRequest } from "next/server";
import { getJob } from "@/lib/queue";
import fs from "fs";
import { Readable } from "stream";

export async function GET(
  _req: NextRequest,
  { params }: { params: { id: string } }
) {
  const job = getJob(params.id);
  if (!job || job.status !== "ready" || !job.filePath) {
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
  const nodeStream = fs.createReadStream(job.filePath);
  const webStream = Readable.toWeb(nodeStream) as unknown as ReadableStream;

  // حذف الملف بعد التسليم (مهمة واحدة = تسليم واحد)
  nodeStream.on("close", () => {
    try {
      if (fs.existsSync(job.filePath!)) fs.unlinkSync(job.filePath!);
      job.status = "delivered";
    } catch {}
  });

  const contentType = job.kind === "video" ? "video/mp4" : "audio/mpeg";
  const fileName = encodeURIComponent(job.fileName ?? `download.${job.kind === "video" ? "mp4" : "mp3"}`);

  return new Response(webStream, {
    headers: {
      "Content-Type": contentType,
      "Content-Length": String(stat.size),
      "Content-Disposition": `attachment; filename*=UTF-8''${fileName}`,
      "Cache-Control": "no-store",
    },
  });
}
