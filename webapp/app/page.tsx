"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import AdModal from "@/components/AdModal";
import {
  IconAlert,
  IconBolt,
  IconCheckCircle,
  IconClock,
  IconDownload,
  IconGift,
  IconHistory,
  IconInfo,
  IconLink,
  IconMoon,
  IconMusic,
  IconRefresh,
  IconSearch,
  IconSun,
  IconUser,
  IconVideo,
  PlatformMark,
} from "@/components/icons";
import { CONFIG } from "@/lib/config";

// ═══════════════════════════════════════════════════════════════
// SnagLoad — واجهة تحميل الفيديو والصوت
// التدفق: رابط ← تحليل ← اختيار الجودة ← محاولة مجانية أو مشاهدة إعلان
// الإعلان: الإعداد والجلسة من الخادم حصراً — لا جلسة = لا مكافأة
// مزوّد الإعلانات يحدده الخادم (startio/webview/admob/disabled) —
// صفحة الويب تعرض إعلان الويب فقط (provider=webview)
// ═══════════════════════════════════════════════════════════════

interface VideoFormat {
  kind: "video" | "audio";
  label: string;
  height?: number;
  abr?: number;
  ext: string;
  sizeBytes: number | null;
}

interface VideoInfo {
  id: string;
  title: string;
  durationSec: number | null;
  thumbnail: string | null;
  uploader: string | null;
  platform: string;
  formats: VideoFormat[];
}

interface Quota {
  freeAvailable: boolean;
  extraAttempts: number;
  totalAttempts: number;
  canDownload: boolean;
  resetsAtMs: number | null;
}

/** جلسة مشاهدة إعلان الويب — يمنحها الخادم ولا تُمنح بدونها مكافأة */
interface AdSession {
  sessionId: string;
  durationSec: number;
  provider?: string;
}

interface JobState {
  id: string;
  status: string;
  progress: number;
  speedText: string;
  etaText: string;
  position: number;
  title: string;
  formatLabel: string;
  kind: string;
  sizeBytes: number | null;
  error: string | null;
}

interface HistoryEntry {
  title: string;
  platform: string;
  format: string;
  at: number;
  url: string;
}

const PLATFORMS = [
  "YouTube",
  "TikTok",
  "Instagram",
  "Twitter/X",
  "Facebook",
  "SoundCloud",
  "Twitch",
  "Reddit",
  "Pinterest",
  "Dailymotion",
  "Vimeo",
  "أخرى",
];

const HERO_FEATURES = [
  "محاولة مجانية كل 24 ساعة",
  "بدون حساب أو تسجيل",
  `حتى ${CONFIG.MAX_FILE_SIZE_MB} ميجابايت للملف`,
];

function fmtBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return "الحجم غير معروف";
  const mb = bytes / (1024 * 1024);
  if (mb >= 1024) return `${(mb / 1024).toFixed(2)} GB`;
  if (mb >= 1) return `${(mb / 1024).toFixed(1)} MB`;
  return `${(bytes / 1024).toFixed(0)} KB`;
}

function fmtDuration(s?: number | null): string {
  if (!s || s <= 0) return "";
  const h = Math.floor(s / 3600);
  const m = Math.floor((s % 3600) / 60);
  const sec = Math.floor(s % 60);
  return h > 0
    ? `${h}:${String(m).padStart(2, "0")}:${String(sec).padStart(2, "0")}`
    : `${m}:${String(sec).padStart(2, "0")}`;
}

function getDeviceId(): string {
  if (typeof window === "undefined") return "";
  let id = localStorage.getItem("vd-device");
  if (!id) {
    id =
      typeof crypto !== "undefined" && crypto.randomUUID
        ? crypto.randomUUID()
        : `d${Date.now()}${Math.random().toString(36).slice(2, 10)}`;
    localStorage.setItem("vd-device", id);
  }
  return id;
}

export default function Home() {
  const [url, setUrl] = useState("");
  const [theme, setTheme] = useState<"dark" | "light">("dark");
  const [analyzing, setAnalyzing] = useState(false);
  const [video, setVideo] = useState<VideoInfo | null>(null);
  const [demo, setDemo] = useState(false);
  const [demoReason, setDemoReason] = useState("");
  const [tab, setTab] = useState<"video" | "audio">("video");
  const [quota, setQuota] = useState<Quota | null>(null);
  const [job, setJob] = useState<JobState | null>(null);
  const [error, setError] = useState("");
  const [adOpen, setAdOpen] = useState(false);
  const [adBusy, setAdBusy] = useState(false);
  const [adSession, setAdSession] = useState<AdSession | null>(null);
  const [adCode, setAdCode] = useState<string | null>(null);
  const [history, setHistory] = useState<HistoryEntry[]>([]);
  const [pendingDownload, setPendingDownload] = useState<{
    kind: "video" | "audio";
    format: VideoFormat;
  } | null>(null);
  const pollRef = useRef<ReturnType<typeof setInterval> | null>(null);

  // ─── الإقلاع ───
  useEffect(() => {
    const t = (localStorage.getItem("vd-theme") as "dark" | "light") || "dark";
    setTheme(t);
    document.documentElement.setAttribute("data-theme", t);
    try {
      setHistory(JSON.parse(localStorage.getItem("vd-history") || "[]"));
    } catch {}
    refreshQuota();
  }, []);

  const refreshQuota = useCallback(async () => {
    try {
      const res = await fetch(`/api/quota?deviceId=${getDeviceId()}`);
      const data = await res.json();
      if (data.ok) setQuota(data.quota);
    } catch {}
  }, []);

  const toggleTheme = () => {
    const t = theme === "dark" ? "light" : "dark";
    setTheme(t);
    localStorage.setItem("vd-theme", t);
    document.documentElement.setAttribute("data-theme", t);
  };

  // ─── التحليل ───
  const analyze = async () => {
    if (!url.trim() || analyzing) return;
    setAnalyzing(true);
    setError("");
    setVideo(null);
    setJob(null);
    try {
      const res = await fetch("/api/analyze", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ url: url.trim() }),
      });
      const data = await res.json();
      if (!data.ok) {
        setError(data.error || "تعذر تحليل الرابط");
      } else {
        setVideo(data.video);
        setDemo(!!data.demo);
        setDemoReason(data.demoReason || "");
        const hasVid = data.video.formats.some((f: VideoFormat) => f.kind === "video");
        setTab(hasVid ? "video" : "audio");
      }
    } catch {
      setError("تعذر الاتصال بالخادم — تحقق من الشبكة");
    } finally {
      setAnalyzing(false);
    }
  };

  // ─── فتح نافذة الإعلان: الإعدادات والجلسة من الخادم حصراً ───
  // لا إعلان مُعد على الخادم = رسالة واضحة ولا مكافأة (لا عدّاد محايد).
  // صفحة الويب تعرض إعلان الويب فقط (provider=webview) — إعلانات
  // Start.io/AdMob تطبيقية حصراً ولا تُمنح من صفحة الويب أبداً.
  const openAdModal = useCallback(async () => {
    try {
      const cfgRes = await fetch("/api/ads/config");
      const cfg = await cfgRes.json();
      if (!cfg.ok || !cfg.available) {
        setError("لا يوجد إعلان متاح حالياً، حاول بعد قليل");
        setPendingDownload(null);
        return;
      }
      const res = await fetch("/api/ads/session", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ deviceId: getDeviceId() }),
      });
      const data = await res.json();
      if (!data.ok || !data.sessionId) {
        setError(data.error || "لا يوجد إعلان متاح حالياً، حاول بعد قليل");
        setPendingDownload(null);
        return;
      }
      // مزوّد غير ويبي (startio/admob) = لا مساحة إعلانية هنا —
      // الجلسة اليتيمة تُحذف على الخادم تلقائياً بلا أي منح
      if (data.provider && data.provider !== "webview") {
        setError("لا يوجد إعلان متاح حالياً، حاول بعد قليل");
        setPendingDownload(null);
        return;
      }
      setAdSession({
        sessionId: data.sessionId,
        durationSec: data.durationSec,
        provider: data.provider,
      });
      // كود الإعلان من الجلسة أولاً (أحدث قيمة من الخادم) ثم الإعداد
      setAdCode(data.code || cfg.code || null);
      setAdOpen(true);
    } catch {
      setError("تعذر الاتصال بالخادم — حاول بعد قليل");
      setPendingDownload(null);
    }
  }, []);

  // ─── بدء التحميل (مع نظام المحاولات) ───
  const startDownload = async (
    kind: "video" | "audio",
    format: VideoFormat,
    retries = 0
  ): Promise<boolean> => {
    setError("");
    try {
      const res = await fetch("/api/download", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          url: url.trim(),
          kind,
          height: format.height,
          abr: format.abr,
          title: video?.title,
          demo,
          deviceId: getDeviceId(),
        }),
      });
      const data = await res.json();
      if (res.status === 402 && data.needAd) {
        setQuota(data.quota);
        setPendingDownload({ kind, format });
        await openAdModal();
        return false;
      }
      if (!data.ok) {
        setError(data.error || "تعذر بدء التحميل");
        refreshQuota();
        return false;
      }
      refreshQuota();
      const j: JobState = {
        id: data.jobId,
        status: "queued",
        progress: 0,
        speedText: "",
        etaText: "",
        position: data.position ?? 0,
        title: video?.title ?? "",
        formatLabel: format.label,
        kind,
        sizeBytes: null,
        error: null,
      };
      setJob(j);
      startPolling(data.jobId);
      return true;
    } catch {
      setError("تعذر الاتصال بالخادم");
      return false;
    }
  };

  // ─── متابعة حالة المهمة ───
  const startPolling = (jobId: string) => {
    if (pollRef.current) clearInterval(pollRef.current);
    pollRef.current = setInterval(async () => {
      try {
        const res = await fetch(`/api/job/${jobId}`);
        const data = await res.json();
        if (!data.ok) {
          stopPolling();
          setJob(null);
          setError("انتهت المهمة");
          return;
        }
        const j = data.job;
        setJob((prev) => (prev ? { ...prev, ...j } : prev));
        if (j.status === "ready") {
          stopPolling();
          // تنزيل الملف تلقائياً
          const a = document.createElement("a");
          a.href = `/api/file/${jobId}`;
          a.download = "";
          document.body.appendChild(a);
          a.click();
          a.remove();
          // إضافة للسجل
          setJob((prev) => (prev ? { ...prev, status: "delivered", progress: 100 } : prev));
          const entry: HistoryEntry = {
            title: j.title || "تحميل",
            platform: video?.platform ?? "",
            format: j.formatLabel,
            at: Date.now(),
            url: url.trim(),
          };
          setHistory((h) => {
            const next = [entry, ...h].slice(0, 10);
            localStorage.setItem("vd-history", JSON.stringify(next));
            return next;
          });
          refreshQuota();
        }
        if (j.status === "failed") {
          stopPolling();
          setError(j.error || "فشل التحميل — أُعيدت محاولتك");
          refreshQuota();
        }
      } catch {}
    }, 1200);
  };

  const stopPolling = () => {
    if (pollRef.current) {
      clearInterval(pollRef.current);
      pollRef.current = null;
    }
  };

  useEffect(() => () => stopPolling(), []);

  // ─── إتمام الإعلان (جلسة خادمية + زمن بساعة الخادم) ───
  const handleAdComplete = async (): Promise<boolean> => {
    setAdBusy(true);
    try {
      if (!adSession?.sessionId) {
        setError("جلسة الإعلان غير صالحة — أعد المحاولة");
        setTimeout(() => setAdOpen(false), 1200);
        setAdBusy(false);
        return false;
      }
      const res = await fetch("/api/ad-reward", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          deviceId: getDeviceId(),
          sessionId: adSession.sessionId,
        }),
      });
      const data = await res.json();
      setQuota(data.quota);
      if (!data.ok) {
        setError(data.error || "تعذر منح المكافأة");
        setTimeout(() => setAdOpen(false), 1200);
        setAdBusy(false);
        return false;
      }
      setAdSession(null);
      // إكمال التحميل المعلّق تلقائياً بعد المكافأة
      setTimeout(async () => {
        setAdOpen(false);
        setAdBusy(false);
        if (pendingDownload) {
          await startDownload(pendingDownload.kind, pendingDownload.format);
          setPendingDownload(null);
        }
      }, 1400);
      return true;
    } catch {
      setAdBusy(false);
      return false;
    }
  };

  const quotaText = quota
    ? quota.totalAttempts > 0
      ? `محاولاتك: ${quota.totalAttempts}${quota.extraAttempts > 0 ? ` (+${quota.extraAttempts} من الإعلانات)` : ""}`
      : "لا توجد محاولات — شاهد إعلاناً"
    : "…";

  const videoFormats = video?.formats.filter((f) => f.kind === "video") ?? [];
  const audioFormats = video?.formats.filter((f) => f.kind === "audio") ?? [];

  const jobStatus =
    job?.status === "queued"
      ? { label: "في الطابور", tone: "info" }
      : job?.status === "downloading" || job?.status === "processing"
      ? { label: "جاري التحميل", tone: "accent" }
      : job?.status === "ready" || job?.status === "delivered"
      ? { label: "اكتمل", tone: "ok" }
      : job?.status === "failed"
      ? { label: "فشل", tone: "error" }
      : { label: "", tone: "" };

  return (
    <div className="container">
      <header>
        <div className="brand">
          <span className="logo">
            <IconDownload size={22} />
          </span>
          <span>SnagLoad</span>
        </div>
        <div className="header-actions">
          <div className={`quota-badge ${quota && quota.totalAttempts === 0 ? "empty" : ""}`}>
            <span className="dot" />
            <span>{quotaText}</span>
          </div>
          <button className="theme-btn" onClick={toggleTheme} title="تبديل الوضع">
            {theme === "dark" ? <IconSun size={18} /> : <IconMoon size={18} />}
          </button>
        </div>
      </header>

      <section className="hero">
        <h1>حمّل أي فيديو من أي منصة</h1>
        <p>
          الصق الرابط فقط — اختر جودة الفيديو أو استخرج الصوت MP3،
          من يوتيوب وتيك توك وانستغرام وأكثر.
        </p>

        <div className="url-box">
          <span className="url-icon">
            <IconLink size={18} />
          </span>
          <input
            type="url"
            dir="ltr"
            placeholder="https://www.youtube.com/watch?v=..."
            value={url}
            onChange={(e) => setUrl(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && analyze()}
            disabled={analyzing}
          />
          <button
            className="btn btn-primary"
            onClick={analyze}
            disabled={analyzing || !url.trim()}
          >
            {analyzing ? (
              <>
                <span className="spinner" /> جاري التحليل
              </>
            ) : (
              <>
                <IconSearch size={17} /> تحليل الرابط
              </>
            )}
          </button>
        </div>

        <div className="hero-features">
          {HERO_FEATURES.map((f) => (
            <span key={f} className="feature-pill">
              <IconCheckCircle size={14} /> {f}
            </span>
          ))}
        </div>

        <div className="platforms">
          {PLATFORMS.map((name) => (
            <span key={name} className="chip">
              <PlatformMark name={name} size={16} /> {name}
            </span>
          ))}
        </div>
      </section>

      {error && (
        <div className="alert error">
          <IconAlert size={18} /> {error}
        </div>
      )}

      {/* ═══ نتيجة التحليل ═══ */}
      {video && (
        <div className="card">
          <div className="video-head">
            {video.thumbnail ? (
              // eslint-disable-next-line @next/next/no-img-element
              <img className="video-thumb" src={video.thumbnail} alt="" referrerPolicy="no-referrer" />
            ) : (
              <div className="video-thumb empty" />
            )}
            <div className="video-meta">
              <h3>{video.title}</h3>
              <div className="sub">
                <span className="meta-item">
                  <PlatformMark name={video.platform || "أخرى"} size={15} />
                  {video.platform || "منصة"}
                </span>
                {video.uploader && (
                  <span className="meta-item">
                    <IconUser size={14} /> {video.uploader}
                  </span>
                )}
                {video.durationSec ? (
                  <span className="meta-item">
                    <IconClock size={14} /> {fmtDuration(video.durationSec)}
                  </span>
                ) : null}
              </div>
            </div>
          </div>

          {demo && (
            <div className="demo-banner">
              <IconInfo size={16} />
              <span>
                وضع المعاينة التجريبي: بيانات توضيحية لأن هذه البيئة لا تصل
                للمنصات مباشرة. على الخادم الحقيقي ستظهر معلومات الفيديو الفعلية.
                {demoReason && ` السبب: ${demoReason}`}
              </span>
            </div>
          )}

          <div className="tabs">
            <button
              className={`tab ${tab === "video" ? "active" : ""}`}
              onClick={() => setTab("video")}
              disabled={!videoFormats.length}
            >
              <IconVideo size={16} /> فيديو {videoFormats.length ? `(${videoFormats.length})` : ""}
            </button>
            <button
              className={`tab ${tab === "audio" ? "active" : ""}`}
              onClick={() => setTab("audio")}
              disabled={!audioFormats.length}
            >
              <IconMusic size={16} /> صوت MP3 {audioFormats.length ? `(${audioFormats.length})` : ""}
            </button>
          </div>

          {(tab === "video" ? videoFormats : audioFormats).map((f) => (
            <div key={f.label} className="fmt-row">
              <div className="fmt-info">
                <span className={`fmt-icon ${f.kind}`}>
                  {f.kind === "video" ? <IconVideo size={17} /> : <IconMusic size={17} />}
                </span>
                <div>
                  <div className="fmt-name">{f.label}</div>
                  <div className="fmt-size">{fmtBytes(f.sizeBytes)} · {f.ext.toUpperCase()}</div>
                </div>
              </div>
              <button
                className="btn btn-primary"
                onClick={() => startDownload(f.kind, f)}
              >
                <IconDownload size={15} /> تحميل
              </button>
            </div>
          ))}
        </div>
      )}

      {/* ═══ حالة التحميل ═══ */}
      {job && (
        <div className={`card job-card tone-${jobStatus.tone}`}>
          <div className="job-head">
            <div className={`status-pill tone-${jobStatus.tone}`}>
              {jobStatus.tone === "ok" && <IconCheckCircle size={15} />}
              {jobStatus.tone === "error" && <IconAlert size={15} />}
              {jobStatus.tone === "info" && <IconClock size={15} />}
              {jobStatus.tone === "accent" && <IconDownload size={15} />}
              {jobStatus.label}
            </div>
            <p className="job-title">
              {job.title} — {job.formatLabel}
            </p>
          </div>

          {job.status === "queued" && (
            <div className="alert info">
              <IconClock size={17} /> موقعك في الطابور: {job.position + 1} — سيبدأ
              التحميل تلقائياً
            </div>
          )}

          {(job.status === "downloading" || job.status === "processing") && (
            <div className="progress-wrap">
              <div className="progress-bar">
                <div className="progress-fill" style={{ width: `${job.progress}%` }} />
              </div>
              <div className="progress-meta">
                <span className="progress-pct">{Math.round(job.progress)}%</span>
                <span>
                  {job.speedText && (
                    <>
                      <IconBolt size={13} className="inline-icon" /> {job.speedText}
                    </>
                  )}
                  {job.etaText && ` · متبقي ${job.etaText}`}
                </span>
              </div>
            </div>
          )}

          {(job.status === "ready" || job.status === "delivered") && (
            <div className="success-box">
              <IconCheckCircle size={22} />
              <div>
                <strong>{job.status === "ready" ? "الملف جاهز" : "تم تحميل الملف بنجاح"}</strong>
                <p>
                  {job.status === "ready"
                    ? "بدأ التنزيل تلقائياً — إن لم يبدأ اضغط الزر أدناه"
                    : "وجدته في مجلد التنزيلات لديك"}
                </p>
              </div>
              {job.status === "ready" && (
                <a className="btn btn-primary" href={`/api/file/${job.id}`}>
                  <IconDownload size={15} /> حفظ الملف الآن
                </a>
              )}
            </div>
          )}
        </div>
      )}

      {/* ═══ سجل التحميلات ═══ */}
      {history.length > 0 && (
        <div className="card">
          <div className="section-title">
            <IconHistory size={17} /> سجل التحميلات — آخر 10
          </div>
          {history.map((h, i) => (
            <div key={i} className="history-item">
              <span className="h-mark">
                <PlatformMark name={h.platform || "أخرى"} size={15} />
              </span>
              <div className="h-info">
                <div className="h-title">{h.title}</div>
                <div className="h-sub">
                  {h.platform || "منصة"} · {h.format} ·{" "}
                  {new Date(h.at).toLocaleString("ar", {
                    hour: "2-digit",
                    minute: "2-digit",
                    day: "numeric",
                    month: "short",
                  })}
                </div>
              </div>
              <button
                className="btn btn-ghost"
                onClick={() => {
                  setUrl(h.url);
                  setVideo(null);
                  setJob(null);
                  window.scrollTo({ top: 0, behavior: "smooth" });
                }}
              >
                <IconRefresh size={14} /> تحميل مجدداً
              </button>
            </div>
          ))}
        </div>
      )}

      {/* ═══ معلومات النظام ═══ */}
      <div className="card">
        <div className="section-title">
          <IconGift size={17} /> كيف يعمل نظام المحاولات؟
        </div>
        <p className="muted">
          محاولة واحدة مجانية كل 24 ساعة لكل جهاز. بعدها، كل محاولة إضافية
          تُفتح بمشاهدة إعلان قصير — بدون حسابات ولا اشتراكات. الحد الأقصى للملف {CONFIG.MAX_FILE_SIZE_MB} ميجابايت،
          والتحميلات تعمل عبر طابور ذكي يضمن استقرار الخادم تحت الضغط.
        </p>
      </div>

      <footer>
        <div className="footer-brand">
          <span className="logo small">
            <IconDownload size={15} />
          </span>
          <strong>SnagLoad</strong>
        </div>
        <div className="footer-meta">
          محرك yt-dlp مفتوح المصدر · حد الملف {CONFIG.MAX_FILE_SIZE_MB}MB ·
          طابور متزامن {CONFIG.MAX_CONCURRENT_DOWNLOADS}
        </div>
        <div className="note">
          استخدم الأداة للمحتوى المسموح بتحميله فقط، واحترم حقوق أصحاب
          المحتوى وشروط المنصات.
        </div>
      </footer>

      <AdModal
        open={adOpen}
        code={adCode}
        durationSec={adSession?.durationSec ?? CONFIG.WEB_AD_DURATION_SEC}
        onComplete={handleAdComplete}
        onClose={() => {
          if (!adBusy) {
            setAdOpen(false);
            setAdSession(null);
            setPendingDownload(null);
          }
        }}
        busy={adBusy}
      />
    </div>
  );
}
