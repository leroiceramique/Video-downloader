"use client";

// ═══════════════════════════════════════════════════════════════
// نافذة الإعلان — نظام «شاهد إعلاناً ← احصل على محاولة»
// حالياً: إعلان تجريبي بعدّاد 15 ثانية.
//
// للربط الحقيقي لاحقاً (Adsterra / PropellerAds):
// 1) ضع المفاتيح في .env.local → AD_PROVIDER, AD_BANNER_KEY ...
// 2) ضع كود البانر داخل <AdStage> أدناه مكان «موضع الإعلان».
// 3) امنح المكافأة فقط بعد تأكيد الشبكة (S2S Postback) في /api/ad-reward
// ═══════════════════════════════════════════════════════════════

import { useEffect, useState } from "react";
import { IconPlay, IconCheck } from "@/components/icons";
import { CONFIG } from "@/lib/config";

interface AdModalProps {
  open: boolean;
  onComplete: () => boolean | Promise<boolean>;
  onClose: () => void;
  busy?: boolean;
}

export default function AdModal({ open, onComplete, onClose, busy }: AdModalProps) {
  const [seconds, setSeconds] = useState<number>(CONFIG.AD_DURATION_SEC);
  const [claimed, setClaimed] = useState(false);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!open) {
      setSeconds(CONFIG.AD_DURATION_SEC);
      setClaimed(false);
      setError(null);
      return;
    }
    const t = setInterval(() => {
      setSeconds((s) => (s > 0 ? s - 1 : 0));
    }, 1000);
    return () => clearInterval(t);
  }, [open]);

  if (!open) return null;

  const done = seconds <= 0;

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
          {/* ═══ موضع الإعلان الحقيقي — ضع كود الشبكة الإعلانية هنا عند الربط ═══ */}
          {CONFIG.ADS.PROVIDER && CONFIG.ADS.BANNER_KEY ? (
            // عند الربط: أدرج هنا كود Adsterra banner (atOptions / iframe)
            <div id="real-ad-slot" />
          ) : (
            <div className="ad-creative">
              <span className="tag">إعلان تجريبي</span>
              <h4>مساحة إعلانية مخصّصة</h4>
              <p>
                سيظهر هنا إعلان Adsterra أو PropellerAds بعد ربط مفاتيح حسابك.
                المكافأة تُمنح من الخادم بعد اكتمال العداد.
              </p>
              {!done && <div className="ad-count">{seconds} ث</div>}
              {done && (
                <div className="ad-count">
                  <IconCheck size={18} /> اكتمل
                </div>
              )}
            </div>
          )}
        </div>

        {error && <div className="alert error">{error}</div>}

        <div className="ad-actions">
          <button className="btn btn-ghost" onClick={onClose} disabled={busy}>
            لاحقاً
          </button>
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
        </div>
      </div>
    </div>
  );
}
