// ═══════════════════════════════════════════════════════════════
// GET /api/admob/ssv — استدعاء AdMob Server-Side Verification
// تُستدعى هذه النقطة تلقائياً من خوادم Google بعد مشاهدة المستخدم
// إعلاناً مكافئاً حقيقياً (اضبطها في لوحة AdMob: Ad unit →
// Server-side verification → callback URL):
//   https://video-downloader-1-938d.onrender.com/api/admob/ssv
//
// الحماية:
//   1) التحقق من التوقيع الرقمي (RSA legacy / ECDSA v2) بمفاتيح
//      Google العامة — لا منح أبداً بدون توقيع صالح.
//   2) منع إعادة الإرسال: transaction_id يُسجّل 7 أيام — الاستدعاء
//      المكرر لا يمنح شيئاً.
//   3) user_id = deviceId الذي ضبطه التطبيق عبر
//      ServerSideVerificationOptions.setUserId() — المكافأة تذهب
//      للجهاز الذي شاهد الإعلان فعلاً.
// المرجع: https://developers.google.com/admob/android/ssv
// ═══════════════════════════════════════════════════════════════
import { NextRequest, NextResponse } from "next/server";
import { verifySsvSignature } from "@/lib/admobKeys";
import {
  grantSsvReward,
  hasSsvTransaction,
  markSsvTransaction,
  rateLimit,
} from "@/lib/store";
import { getClientIp } from "@/lib/utils";

export const dynamic = "force-dynamic";

export async function GET(req: NextRequest) {
  const ip = getClientIp(req);
  // حد سخي — إعادة محاولات Google المشروعة لا يجب أن تُرفض
  if (!rateLimit(`ssv:${ip}`, 120)) {
    return NextResponse.json({ ok: false, error: "طلبات كثيرة" }, { status: 429 });
  }

  // الاستعلام الخام كما وصل من Google — أساس الرسالة الموقّعة
  const rawQuery = req.nextUrl.search.startsWith("?")
    ? req.nextUrl.search.slice(1)
    : "";
  if (!rawQuery) {
    return NextResponse.json({ ok: false, error: "استعلام فارغ" }, { status: 400 });
  }

  const params = new URLSearchParams(rawQuery);
  const signature = params.get("signature") ?? "";
  const keyId = params.get("key_id") ?? "";
  const transactionId = params.get("transaction_id") ?? "";
  const userId = params.get("user_id") ?? "";
  if (!signature || !keyId || !transactionId || !userId) {
    return NextResponse.json({ ok: false, error: "باراميترات ناقصة" }, { status: 400 });
  }
  if (userId.length > 64 || !/^[\w-]+$/.test(userId)) {
    return NextResponse.json({ ok: false, error: "معرّف مستخدم غير صالح" }, { status: 400 });
  }

  // منع إعادة الإرسال — نفس transaction_id لا يُمنح مرتين أبداً
  if (hasSsvTransaction(transactionId)) {
    return NextResponse.json({ ok: true, already: true });
  }

  // التحقق من توقيع Google — نقطة الحماية الحاسمة
  const valid = await verifySsvSignature(rawQuery, keyId, signature);
  if (!valid) {
    return NextResponse.json({ ok: false, error: "توقيع غير صالح" }, { status: 403 });
  }

  markSsvTransaction(transactionId);
  const result = grantSsvReward(userId);
  // نجاح المنح أو بلوغ السقف — كلاهما 200 حتى لا يعيد Google المحاولة بلا فائدة
  return NextResponse.json({ ok: result.ok, already: false, reason: result.reason ?? null });
}
