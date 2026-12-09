// GET /api/version — معلومات أحدث إصدار من تطبيق أندرويد (واجهة التحديث اليدوي)
// التطبيق يقارن versionCode هنا مع إصداره المثبت؛ إن كان هنا أحدث يعرض
// نافذة «تحديث جديد» وينزّل الـ APK من apkUrl (/api/latest-apk)
import { NextResponse } from "next/server";
import { APP_VERSION } from "@/lib/appVersion";

export async function GET() {
  return NextResponse.json(
    {
      ok: true,
      ...APP_VERSION,
      apkUrl: "/api/latest-apk",
    },
    { headers: { "Cache-Control": "no-store" } }
  );
}
