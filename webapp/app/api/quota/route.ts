// GET /api/quota?deviceId=... — حالة محاولات الجهاز
import { NextRequest, NextResponse } from "next/server";
import { getQuota } from "@/lib/store";

export async function GET(req: NextRequest) {
  const deviceId = req.nextUrl.searchParams.get("deviceId") ?? "";
  if (!deviceId || deviceId.length > 64 || !/^[\w-]+$/.test(deviceId)) {
    return NextResponse.json({ ok: false, error: "معرّف جهاز غير صالح" }, { status: 400 });
  }
  const quota = getQuota(deviceId);
  return NextResponse.json({ ok: true, quota });
}
