"use client";

// ═══════════════════════════════════════════════════════════════
// نافذة الإعلان — نظام «شاهد إعلاناً ← احصل على محاولة»
// الإعداد يأتي من الخادم حصراً (GET /api/ads/config) والجلسة من
// POST /api/ads/session — لا إعلان مُعد = لا مكافأة إطلاقاً.
//
// المكافأة لا تُمنح إلا عبر /api/ad-reward بجلسة صالحة وزمن مقاس
// بساعة الخادم — تسريع ساعة المتصفح أو إعادة الطلبات لا يفيد.
// ═══════════════════════════════════════════════════════════════

import { useEffect, useRef, useState } from "react";
import { IconPlay, IconCheck } from "@/components/icons";

interface AdModalProps {
  open: boolean;
  /** كود الشبكة الإعلانية من الخادم (وسم script/iframe أو رابط مباشر) */
  code: string | null;
  /** مدة العدّاد — من الخادم عبر جلسة الإعلان */
  durationSec: number;
  onComplete: () => boolean | Promise<boolean>;
  onClose: () => void;
  busy?: boolean;
}

/** غلاف صفحة HTML للكود داخل iframe — تُنفّذ السكربتات داخل الإطار المعزول */
function adDocument(code: string): string {
  return `
<!DOCTYPE html><html><head><meta charset="utf-8"/>
<meta name="viewport" content="width=device-width, initial-scale=1"/>
<style>
  html,body{margin:0;padding:0;height:100%;overflow:hidden;background:transparent}
  body{display:flex;align-items:center;justify-content:center}
</style></head><body>${code}</body></html>`.trim();
}

export default function AdModal({
  open,
  code,
  durationSec,
  onComplete,
  onClose,
  busy,
}: AdModalProps) {
  const [seconds, setSeconds] = useState<number>(durationSec);
  const [claimed, setClaimed] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const frameRef = useRef<HTMLIFrameElement | null>(null);

  useEffect(() => {
    if (!open) {
      setSeconds(durationSec);
      setClaimed(false);
      setError(null);
      return;
    }
    const t = setInterval(() => {
      setSeconds((s) => (s > 0 ? s - 1 : 0));
    }, 1000);
    return () => clearInterval(t);
    // durationSec ثابت أثناء فتح النافذة — لا نعيدها عند تغيّره
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  // إعادة بناء الإطار عند كل فتح — الإعلان يُحمّل مرة واحدة لكل مشاهدة
  // (منع إعادة التحميل/التكرار — متوافق مع سياسات الإعلانات)
  useEffect(() => {
    if (!open && frameRef.current) {
      frameRef.current.srcdoc = "";
      frameRef.current.src = "about:blank";
    }
  }, [open]);

  if (!open) return null;

  const done = seconds <= 0;
  const trimmed = (code ?? "").trim();

  const handleClaim = async () => {
    setError(null);
    try {
      const res = await onComplete();
      if (res !== false) setClaimed(true);
    } catch {
      setError("تعذر الحصول على المكافأة — أعد المحاولة");
    }
  };

  return (
    <div className="ad-overlay" onClick={busy ? undefined : onClose}>
      <div className="ad-modal" onClick={(e) => e.stopPropagation()}>
        <h3>
          <IconPlay size={16} /> مشاهدة إعلان
        </h3>
        <p className="hint">
          أكمل مشاهدة الإعلان لتحصل على محاولة تحميل إضافية فوراً
        </p>

        <div className="ad-stage">
          {trimmed ? (
            <iframe
              ref={frameRef}
              title="إعلان"
              className="ad-frame"
              sandbox="allow-scripts allow-popups allow-popups-to-escape-sandbox"
              src={
                trimmed.startsWith("http://") || trimmed.startsWith("https://")
                  ? trimmed
                  : undefined
              }
              srcDoc={
                trimmed.startsWith("http://") || trimmed.startsWith("https://")
                  ? undefined
                  : adDocument(trimmed)
              }
              style={{ width: "100%", height: 240, border: 0, borderRadius: 12 }}
            />
          ) : (
            <div className="ad-creative">
              <h4>لا يوجد إعلان متاح حالياً، حاول بعد قليل</h4>
              <p>لم يُضبط أي إعلان على الخادم بعد — لا توجد مكافأة متاحة الآن.</p>
            </div>
          )}
          {trimmed && !done && <div className="ad-count">{seconds} ث</div>}
          {trimmed && done && (
            <div className="ad-count">
              <IconCheck size={18} /> اكتمل
            </div>
          )}
        </div>

        {error && <div className="alert error">{error}</div>}

        <div className="ad-actions">
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            لاحقاً
          </button>
          {trimmed && (
            <button
              className="btn btn-ad"
              onClick={handleClaim}
              disabled={!done || claimed || busy}
            >
              {busy ? (
                <>
                  <span className="spinner" /> جاري التحقق
                </>
              ) : claimed ? (
                <>
                  <IconCheck size={16} /> تم منح المحاولة
                </>
              ) : done ? (
                "احصل على محاولتك"
              ) : (
                `انتظر ${seconds} ثانية`
              )}
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
