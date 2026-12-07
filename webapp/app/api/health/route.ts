// GET /api/health — فحص صحة الخدمة للمراقبة (UptimeRobot وغيره)
import { NextResponse } from "next/server";
import { queueStats } from "@/lib/queue";

export async function GET() {
  return NextResponse.json({
    ok: true,
    service: "video-downloader-web",
    time: new Date().toISOString(),
    queue: queueStats(),
  });
}
