"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import AdModal from "@/components/AdModal";
import { CONFIG } from "@/lib/config";

// ═══════════════════════════════════════════════════════════════
// SnagLoad — واجهة تحميل الفيديو والصوت
// التدفق: رابط ← تحليل ← اختيار الجودة ← محاولة مجانية أو مشاهدة إعلان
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

const PLATFORM_ICONS: Record<string, string> = {
  YouTube: "▶️",
  "Twitter/X": "𝕏",
  Instagram: "📸",
  TikTok: "🎵",
  Facebook: "📘",
  Dailymotion: "🎬",
  Vimeo: "🎥",
  Reddit: "👽",
  Pinterest: "📌",
  Snapchat: "👻",
  Twitch: "🎮",
  SoundCloud: "🔊",
  أخرى: "🌐",
};

function fmtBytes(bytes?: number | null): string {
  if (!bytes || bytes <= 0) return "الحجم غير معروف";
  const mb = bytes / (1024 * 1024);
  if (mb >= 1024) return `${(mb / 1024).toFixed(2)} GB`;
  if (mb >= 1) return `${mb.toFixed(1)} MB`;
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
        setAdOpen(true);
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

  // ─── إتمام الإعلان ───
  const handleAdComplete = async (): Promise<boolean> => {
    setAdBusy(true);
    try {
      const res = await fetch("/api/ad-reward", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ deviceId: getDeviceId() }),
      });
      const data = await res.json();
      setQuota(data.quota);
      if (!data.ok) {
        setError(data.error || "تعذر منح المكافأة");
        setTimeout(() => setAdOpen(false), 1200);
        return false;
      }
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

  return (
    <div className="container">
      <header>
        <div className="brand">
          <span className="logo">⬇️</span>
          <span>SnagLoad</span>
        </div>
        <div className="header-actions">
          <div className={`quota-badge ${quota && quota.totalAttempts === 0 ? "empty" : ""}`}>
            <span className="dot" />
            <span>{quotaText}</span>
          </div>
          <button className="theme-btn" onClick={toggleTheme} title="تبديل الوضع">
            {theme === "dark" ? "☀️" : "🌙"}
          </button>
        </div>
      </header>

      <section className="hero">
        <h1>حمّل أي فيديو من أي منصة</h1>
        <p>
          الصق الرابط فقط — اختر جودة الفيديو أو استخرج الصوت MP3،
          من يوتيوب وتيك توك وانستغرام وأكثر. محاولتك الأولى مجانية كل يوم.
        </p>

        <div className="url-box">
          <input
            type="url"
            dir="ltr"
            placeholder="https://www.youtube.com/watch?v=..."
            value={url}
            onChange={(e) => setUrl(e.target.value)}
            onKeyDown={(e) => e.key === "Enter" && analyze()}
            disabled={analyzing}
          />
          <button className="btn btn-primary" onClick={analyze} disabled={analyzing || !url.trim()}>
            {analyzing ? (
              <>
                <span className="spinner" /> جاري التحليل
              </>
            ) : (
              "تحليل الرابط"
            )}
          </button>
        </div>

        <div className="platforms">
          {Object.entries(PLATFORM_ICONS).map(([name, icon]) => (
            <span key={name} className="chip">
              {icon} {name}
            </span>
          ))}
        </div>
      </section>

      {error && <div className="alert error">⚠️ {error}</div>}

      {/* ═══ نتيجة التحليل ═══ */}
      {video && (
        <div className="card">
          <div className="video-head">
            {video.thumbnail ? (
              // eslint-disable-next-line @next/next/no-img-element
              <img className="video-thumb" src={video.thumbnail} alt="" referrerPolicy="no-referrer" />
            ) : (
              <div className="video-thumb" />
            )}
            <div className="video-meta">
              <h3>{video.title}</h3>
              <div className="sub">
                <span>{PLATFORM_ICONS[video.platform] ?? "🌐"} {video.platform || "منصة"}</span>
                {video.uploader && <span>👤 {video.uploader}</span>}
                {video.durationSec && <span>⏱ {fmtDuration(video.durationSec)}</span>}
              </div>
            </div>
          </div>

          {demo && (
            <div className="demo-banner">
              🧪 وضع المعاينة التجريبي: بيانات توضيحية لأن هذه البيئة لا تصل
              للمنصات مباشرة. على الخادم الحقيقي ستظهر معلومات الفيديو الفعلية.
              {demoReason && ` السبب: ${demoReason}`}
            </div>
          )}

          <div className="tabs">
            <button
              className={`tab ${tab === "video" ? "active" : ""}`}
              onClick={() => setTab("video")}
              disabled={!videoFormats.length}
            >
              🎬 فيديو {videoFormats.length ? `(${videoFormats.length})` : ""}
            </button>
            <button
              className={`tab ${tab === "audio" ? "active" : ""}`}
              onClick={() => setTab("audio")}
              disabled={!audioFormats.length}
            >
              🎧 صوت MP3 {audioFormats.length ? `(${audioFormats.length})` : ""}
            </button>
          </div>

          {(tab === "video" ? videoFormats : audioFormats).map((f) => (
            <div key={f.label} className="fmt-row">
              <div className="fmt-info">
                <span className={`fmt-icon ${f.kind}`}>
                  {f.kind === "video" ? "🎬" : "🎵"}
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
                تحميل
              </button>
            </div>
          ))}
        </div>
      )}

      {/* ═══ حالة التحميل ═══ */}
      {job && job.status !== "delivered" && (
        <div className="card">
          <div className="section-title">
            {job.status === "queued"
              ? "⏳ في الطابور"
              : job.status === "downloading" || job.status === "processing"
              ? "⬇️ جاري التحميل"
              : job.status === "ready"
              ? "✅ جاهز"
              : job.status === "failed"
              ? "❌ فشل"
              : "📦 تم التسليم"}
          </div>
          <p style={{ color: "var(--text-dim)", fontSize: "0.88rem" }}>
            {job.title} — {job.formatLabel}
          </p>

          {job.status === "queued" && (
            <div className="alert info">
              موقعك في الطابور: {job.position + 1} — سيبدأ التحميل تلقائياً
            </div>
          )}

          {(job.status === "downloading" || job.status === "processing") && (
            <div className="progress-wrap">
              <div className="progress-bar">
                <div className="progress-fill" style={{ width: `${job.progress}%` }} />
              </div>
              <div className="progress-meta">
                <span>{Math.round(job.progress)}%</span>
                <span>
                  {job.speedText && `⚡ ${job.speedText}`}{" "}
                  {job.etaText && `· متبقي ${job.etaText}`}
                </span>
              </div>
            </div>
          )}

          {job.status === "ready" && (
            <a className="btn btn-primary" href={`/api/file/${job.id}`} style={{ display: "inline-block", marginTop: 10, textDecoration: "none" }}>
              ⬇️ حفظ الملف الآن
            </a>
          )}
        </div>
      )}

      {/* ═══ سجل التحميلات ═══ */}
      {history.length > 0 && (
        <div className="card">
          <div className="section-title">🕘 سجل التحميلات — آخر 10</div>
          {history.map((h, i) => (
            <div key={i} className="history-item">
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
                تحميل مجدداً
              </button>
            </div>
          ))}
        </div>
      )}

      {/* ═══ معلومات النظام ═══ */}
      <div className="card">
        <div className="section-title">🎁 كيف يعمل نظام المحاولات؟</div>
        <p style={{ color: "var(--text-dim)", fontSize: "0.9rem" }}>
          محاولة واحدة مجانية كل 24 ساعة لكل جهاز. بعدها، كل محاولة إضافية
          تُفتح بمشاهدة إعلان قصير ({CONFIG.AD_DURATION_SEC} ثانية) — بدون
          حسابات ولا اشتراكات. الحد الأقصى للملف {CONFIG.MAX_FILE_SIZE_MB} ميجابايت،
          والتحميلات تعمل عبر طابور ذكي يضمن استقرار الخادم تحت الضغط.
        </p>
      </div>

      <footer>
        <div>
          <strong>SnagLoad</strong> — محرك yt-dlp مفتوح المصدر · حد الملف{" "}
          {CONFIG.MAX_FILE_SIZE_MB}MB · طابور متزامن {CONFIG.MAX_CONCURRENT_DOWNLOADS}
        </div>
        <div className="note">
          ⚖️ استخدم الأداة للمحتوى المسموح بتحميله فقط، واحترم حقوق أصحاب
          المحتوى وشروط المنصات.
        </div>
      </footer>

      <AdModal
        open={adOpen}
        onComplete={handleAdComplete}
        onClose={() => {
          if (!adBusy) {
            setAdOpen(false);
            setPendingDownload(null);
          }
        }}
        busy={adBusy}
      />
    </div>
  );
}
