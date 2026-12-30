"""
Video Downloader Bot v2 (fixed) — بوت تيليجرام لتحميل الفيديو والصوت من كل المنصات.

الميزات:
  - نظام المحاولات: محاولة مجانية واحدة كل 24 ساعة، وكل محاولة إضافية
    تُفتح بمشاهدة إعلان (تجريبي الآن، جاهز لربط رابط المُعلن الحقيقي).
  - أزرار اختيار الجودة: أفضل جودة / 1080p / 720p / 480p / 360p
  - استخراج الصوت MP3 بجودة 320kbps و 128kbps
  - تحليل الرابط قبل التحميل وإظهار العنوان والمدة والجودات المتاحة

ملاحظة مهمة: حد Bot API في تيليجرام هو 50MB للملفات المرسلة — هذا حد
رسمي من تيليجرام نفسه لا يمكن تجاوزه في البوت (تطبيق الويب يدعم 500MB).
الجودات التي يتجاوز حجمها التقريبي الحد لا تُعرض في الأزرار.

النشر: Render free tier (512MB RAM) عبر render.yaml.
"""

import os
import re
import html
import json
import time
import uuid
import shutil
import logging
import asyncio
import urllib.request
import urllib.parse
from datetime import datetime, timezone
from pathlib import Path
from threading import Thread

# إضافة ملفات static_ffmpeg إلى PATH قبل فحص ffmpeg
try:
    import static_ffmpeg
    static_ffmpeg.add_paths()
    print("[OK] static_ffmpeg paths added", flush=True)
except Exception as e:
    print(f"[WARN] static_ffmpeg failed (non-critical): {e}", flush=True)

from flask import Flask
from telegram import Update, InlineKeyboardButton, InlineKeyboardMarkup
from telegram.ext import (
    Application,
    CommandHandler,
    MessageHandler,
    CallbackQueryHandler,
    ContextTypes,
    filters,
)
from telegram.constants import ParseMode
from telegram.error import Conflict, BadRequest

# ═══════════════════════════════════════════════════════════════
# الإعدادات
# ═══════════════════════════════════════════════════════════════
BOT_TOKEN = os.environ.get("BOT_TOKEN", "").strip()
if not BOT_TOKEN:
    raise RuntimeError("BOT_TOKEN environment variable is missing!")

try:
    ADMIN_IDS = json.loads(os.environ.get("ADMIN_IDS", "[]"))
    if not isinstance(ADMIN_IDS, list):
        ADMIN_IDS = []
except (json.JSONDecodeError, TypeError):
    ADMIN_IDS = []

# ─── نظام المحاولات والإعلانات ───
ATTEMPT_RESET_MS = 24 * 60 * 60 * 1000  # تجدد المحاولة المجانية كل 24 ساعة
AD_DURATION_SEC = 15                    # مدة عداد مشاهدة الإعلان
AD_MIN_INTERVAL_SEC = 20                # أقل فاصل بين إعلان ومكافأته (حماية)
AD_DAILY_CAP = 20                       # أقصى إعلانات يومياً لكل مستخدم
AD_URL = os.environ.get("AD_URL", "").strip()  # رابط المُعلن الحقيقي (اختياري)

# ─── حدود التحميل ───
MAX_FILE_SIZE_MB = 50
ANALYZE_TIMEOUT = 45
DOWNLOAD_TIMEOUT = 240

STATS_FILE = Path("/tmp/bot_stats.json")
DOWNLOAD_DIR = Path("/tmp/downloads")
DOWNLOAD_DIR.mkdir(parents=True, exist_ok=True)

HAS_FFMPEG = shutil.which("ffmpeg") is not None
print(f"[OK] ffmpeg={'FOUND' if HAS_FFMPEG else 'NOT FOUND'}", flush=True)

# تنظيف أي ملفات متبقية من تشغيل سابق
for entry in DOWNLOAD_DIR.iterdir():
    try:
        if entry.is_dir():
            shutil.rmtree(entry, ignore_errors=True)
        else:
            entry.unlink(missing_ok=True)
    except Exception:
        pass

# ═══════════════════════════════════════════════════════════════
# السجلات
# ═══════════════════════════════════════════════════════════════
# hostname في Render = معرّف فريد لكل حاوية — إن ظهر hostname مختلفان يلتقمان
# في السجلات فمصدر التعارض حاوية ثانية، لا هذه العملية.
HOSTNAME = os.uname().nodename
PID = os.getpid()
_conflict_count = 0


def _utcnow() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="seconds")


logging.basicConfig(
    format="%(asctime)s [%(levelname)s] [pid=%(process)d] %(message)s",
    level=logging.INFO,
)
logger = logging.getLogger(__name__)

# ═══════════════════════════════════════════════════════════════
# فحص صحة Flask (مطلوب من Render)
# ═══════════════════════════════════════════════════════════════
flask_app = Flask("")


@flask_app.route("/")
def health():
    return "OK", 200


# ═══════════════════════════════════════════════════════════════
# التحكم بالتزامن — يحمي الخادم من الضغط
# ═══════════════════════════════════════════════════════════════
_dl_semaphore = asyncio.Semaphore(1)


# ═══════════════════════════════════════════════════════════════
# الإحصائيات + مخزن المحاولات
# ═══════════════════════════════════════════════════════════════
def _empty_stats() -> dict:
    return {
        "total_downloads": 0,
        "users": {},
        "started_at": time.strftime("%Y-%m-%dT%H:%M:%SZ"),
    }


def load_stats() -> dict:
    if STATS_FILE.exists():
        try:
            return json.loads(STATS_FILE.read_text(encoding="utf-8"))
        except (json.JSONDecodeError, OSError):
            pass
    return _empty_stats()


def save_stats(stats: dict):
    """حفظ ذري (atomic) لتفادي تلف ملف الإحصائيات."""
    try:
        tmp_file = STATS_FILE.with_suffix(".json.tmp")
        tmp_file.write_text(
            json.dumps(stats, ensure_ascii=False, indent=2),
            encoding="utf-8",
        )
        os.replace(tmp_file, STATS_FILE)
    except Exception as e:
        logger.warning(f"Failed to save stats: {e}")


def _today() -> str:
    return time.strftime("%Y-%m-%d")


def get_user(stats: dict, uid: str) -> dict:
    if uid not in stats["users"]:
        stats["users"][uid] = {
            "username": "",
            "first_name": "",
            "first_seen": time.strftime("%Y-%m-%dT%H:%M:%SZ"),
            "downloads": 0,
            "success": 0,
            "fail": 0,
            "ads_watched": 0,
            "free_used_at": None,      # آخر استخدام للمحاولة المجانية (epoch ms)
            "extra_attempts": 0,       # محاولات مكتسبة من الإعلانات
            "last_ad_at": 0,           # آخر مكافأة إعلانية (epoch ms)
            "ads_date": _today(),
            "ads_today": 0,
        }
    u = stats["users"][uid]
    if u.get("ads_date") != _today():
        u["ads_date"] = _today()
        u["ads_today"] = 0
    return u


def _free_available(u: dict) -> bool:
    free_used = u.get("free_used_at")
    return free_used is None or int(time.time() * 1000) - free_used >= ATTEMPT_RESET_MS


def has_attempt(u: dict) -> bool:
    return _free_available(u) or u.get("extra_attempts", 0) > 0


def consume_attempt(u: dict) -> tuple[bool, str | None, int | None]:
    """يستهلك محاولة ويعيد (نجح؟, نوعها 'free'|'extra', القيمة السابقة للمجانية)."""
    if _free_available(u):
        prev_free = u.get("free_used_at")
        u["free_used_at"] = int(time.time() * 1000)
        u["downloads"] = u.get("downloads", 0) + 1
        return True, "free", prev_free
    if u.get("extra_attempts", 0) > 0:
        u["extra_attempts"] -= 1
        u["downloads"] = u.get("downloads", 0) + 1
        return True, "extra", None
    return False, None, None


def refund_attempt(u: dict, consumed_kind: str | None = None, prev_free_used_at: int | None = None):
    """استرجاع المحاولة عند فشل خارج عن إرادة المستخدم."""
    if consumed_kind == "free":
        u["free_used_at"] = prev_free_used_at
    else:
        u["extra_attempts"] = u.get("extra_attempts", 0) + 1
    if u.get("downloads", 0) > 0:
        u["downloads"] -= 1


def attempts_left(u: dict) -> int:
    return (1 if _free_available(u) else 0) + u.get("extra_attempts", 0)


def can_watch_ad(u: dict) -> tuple[bool, str]:
    """التحقق من أهلية المستخدم لمشاهدة إعلان قبل بدء العداد."""
    now_ms = int(time.time() * 1000)
    if now_ms - u.get("last_ad_at", 0) < AD_MIN_INTERVAL_SEC * 1000:
        return False, "انتظر قليلاً بين كل إعلان ومكافأته."
    if u.get("ads_today", 0) >= AD_DAILY_CAP:
        return False, "بلغت الحد اليومي الأقصى للإعلانات."
    return True, ""


def grant_ad_reward(u: dict) -> tuple[bool, str]:
    """منح محاولة بعد انتهاء مشاهدة الإعلان — مع حماية من التلاعب."""
    ok, reason = can_watch_ad(u)
    if not ok:
        return False, reason
    u["last_ad_at"] = int(time.time() * 1000)
    u["ads_today"] = u.get("ads_today", 0) + 1
    u["ads_watched"] = u.get("ads_watched", 0) + 1
    u["extra_attempts"] = u.get("extra_attempts", 0) + 1
    return True, ""


def record_usage(user_id: int, username: str | None, first_name: str | None, success: bool):
    stats = load_stats()
    u = get_user(stats, str(user_id))
    u["username"] = username or ""
    u["first_name"] = first_name or ""
    if success:
        u["success"] = u.get("success", 0) + 1
        stats["total_downloads"] = stats.get("total_downloads", 0) + 1
    else:
        u["fail"] = u.get("fail", 0) + 1
    save_stats(stats)


# ═══════════════════════════════════════════════════════════════
# كشف المنصة والروابط
# ═══════════════════════════════════════════════════════════════
URL_PATTERN = re.compile(r"https?://[^\s<>\"']+")


def detect_platform(url: str) -> str:
    u = url.lower()
    platforms = [
        ("youtube.com", "youtu.be", "YouTube"),
        ("x.com", "twitter.com", "Twitter/X"),
        ("instagram.com", None, "Instagram"),
        ("tiktok.com", "vt.tiktok.com", "TikTok"),
        ("facebook.com", "fb.watch", "Facebook"),
        ("dailymotion.com", "dai.ly", "Dailymotion"),
        ("vimeo.com", None, "Vimeo"),
        ("reddit.com", None, "Reddit"),
        ("pinterest.com", None, "Pinterest"),
        ("snapchat.com", None, "Snapchat"),
        ("soundcloud.com", None, "SoundCloud"),
    ]
    for p1, p2, name in platforms:
        if p1 in u or (p2 and p2 in u):
            return name
    return "أخرى"


def _is_tiktok(url: str) -> bool:
    u = url.lower()
    return "tiktok.com" in u or "vt.tiktok.com" in u


def _esc(text: object) -> str:
    """تهريب النص لاستخدامه بأمان مع ParseMode.HTML."""
    return html.escape(str(text or ""))


# ═══════════════════════════════════════════════════════════════
# أدوات مساعدة للملفات (مجلد مستقل لكل تحميل لمنع التضارب)
# ═══════════════════════════════════════════════════════════════
def _make_job_dir() -> Path:
    job_dir = DOWNLOAD_DIR / uuid.uuid4().hex
    job_dir.mkdir(parents=True, exist_ok=True)
    return job_dir


def _cleanup_job_dir(job_dir: Path | None):
    if job_dir and job_dir.exists():
        shutil.rmtree(job_dir, ignore_errors=True)


def _read_info_json(job_dir: Path) -> dict:
    try:
        for f in job_dir.iterdir():
            if f.name.endswith(".info.json"):
                data = json.loads(f.read_text(encoding="utf-8"))
                f.unlink(missing_ok=True)
                return data
    except Exception as e:
        logger.warning(f"Failed to read info.json: {e}")
    return {}


def _find_downloaded_file(job_dir: Path, ext_hint: str = "") -> str | None:
    try:
        files = sorted(
            [
                f for f in job_dir.iterdir()
                if f.is_file()
                and not f.name.endswith(".info.json")
                and not f.name.endswith(".part")
                and not f.name.endswith(".ytdl")
                and f.stat().st_size > 0
            ],
            key=lambda f: f.stat().st_mtime,
            reverse=True,
        )
        if ext_hint:
            hint = f".{ext_hint.lower().lstrip('.')}"
            for f in files:
                if f.suffix.lower() == hint:
                    return str(f)
        return str(files[0]) if files else None
    except Exception:
        return None


def _categorize_error(err_text: str) -> str:
    err_lower = err_text.lower()
    if "file is larger" in err_lower or "max_filesize" in err_lower:
        return f"الملف أكبر من حد تيليجرام ({MAX_FILE_SIZE_MB} ميجابايت)."
    if "unsupported url" in err_lower:
        return "هذا الرابط غير مدعوم."
    if "video unavailable" in err_lower or "not found" in err_lower:
        return "الفيديو غير موجود أو محذوف."
    if "private video" in err_lower:
        return "الفيديو خاص — لا يمكن الوصول إليه."
    if "sign in to confirm" in err_lower or "bot" in err_lower:
        return "المنصة تطلب تحققاً من هذا الخادم (مؤقت — أعد المحاولة لاحقاً)."
    if "age" in err_lower and "restrict" in err_lower:
        return "الفيديو مقيد العمر أو يتطلب تسجيل دخول."
    if "georestriction" in err_lower or "not available in your country" in err_lower:
        return "الفيديو غير متوفر في منطقة الخادم."
    if "live" in err_lower and ("event" in err_lower or "stream" in err_lower or "cannot" in err_lower):
        return "لا يمكن تحميل البث المباشر."
    if "no video formats" in err_lower or "no formats" in err_lower:
        return "لا توجد صيغ قابلة للتحميل لهذا الرابط."
    if "ffmpeg" in err_lower and "not found" in err_lower:
        return "خطأ في معالجة الصوت والصورة (ffmpeg)."
    if "timeout" in err_lower:
        return "انتهت مهلة الاتصال — أعد المحاولة."
    return f"خطأ: {err_text[:120]}"


def _download_file(req, filepath: str):
    """تنزيل ملف من URL إلى المسار (حاجب)."""
    with urllib.request.urlopen(req, timeout=60) as resp:
        with open(filepath, "wb") as f:
            while True:
                chunk = resp.read(1024 * 64)
                if not chunk:
                    break
                f.write(chunk)


# ═══════════════════════════════════════════════════════════════
# محرك yt-dlp
# ═══════════════════════════════════════════════════════════════
async def _run_ytdlp(cmd: list, timeout: int = DOWNLOAD_TIMEOUT):
    proc = await asyncio.create_subprocess_exec(
        *cmd,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=timeout)
    except asyncio.TimeoutError:
        logger.warning(f"yt-dlp timeout ({timeout}s)")
        try:
            proc.kill()
        except ProcessLookupError:
            pass
        try:
            await asyncio.wait_for(proc.wait(), timeout=5)
        except asyncio.TimeoutError:
            pass
        return (proc.returncode if proc.returncode is not None else -1), b"", b"TIMEOUT"
    return (proc.returncode if proc.returncode is not None else -1), stdout, stderr


async def analyze_url(url: str) -> dict:
    """تحليل سريع للرابط: العنوان، المدة، الجودات المتاحة."""
    cmd = [
        "yt-dlp", "-J", "--no-playlist", "--no-warnings",
        "--socket-timeout", "25", "--retries", "2",
        url,
    ]
    returncode, stdout, stderr = await _run_ytdlp(cmd, timeout=ANALYZE_TIMEOUT)
    if returncode != 0 or not stdout.strip():
        err = (
            stderr.decode("utf-8", errors="replace").strip()
            or stdout.decode("utf-8", errors="replace").strip()
        )
        raise RuntimeError(_categorize_error(err or f"rc={returncode}"))
    return json.loads(stdout.decode("utf-8", errors="replace"))


def build_format_buttons(info: dict) -> list[tuple[str, str, str]]:
    """استخراج الجودات المتاحة: (label, kind, param).
    يفلتر الجودات التي يتجاوز حجمها التقريبي حد تيليجرام."""
    duration = info.get("duration") or 0
    formats = info.get("formats") or []

    heights_seen = sorted(
        {
            f["height"] for f in formats
            if isinstance(f.get("height"), int) and f.get("vcodec") != "none"
        },
        reverse=True,
    )
    has_audio = any(f.get("acodec") and f.get("acodec") != "none" for f in formats)

    options: list[tuple[str, str, str]] = []
    video_options: list[tuple[str, str, str]] = []

    for h in heights_seen:
        matching = [f for f in formats if f.get("height") == h and f.get("vcodec") != "none"]
        # تقدير الحجم باستخدام filesize أو filesize_approx أو tbr × المدة
        est_mb = 0.0
        sizes = [
            f.get("filesize") or f.get("filesize_approx") or 0
            for f in matching
        ]
        if any(sizes):
            est_mb = max(sizes) / (1024 * 1024)
        elif duration:
            vbit = max((f.get("tbr") or 0) for f in matching) or 0
            est_mb = (vbit * duration * 1000) / 8 / (1024 * 1024)

        if est_mb > MAX_FILE_SIZE_MB * 0.95:
            continue
        video_options.append((f"🎬 {h}p", "video", str(h)))
        if len(video_options) >= 4:
            break

    if video_options or heights_seen:
        # إضافة خيار أفضل جودة فقط إذا كان هناك جودة مناسبة للحجم أو لا توجد تقديرات
        if video_options:
            options.append(("⚡ أفضل جودة", "video", "best"))
            options.extend(video_options)

    if has_audio and HAS_FFMPEG:
        options.append(("🎧 MP3 320", "audio", "320"))
        options.append(("🎧 MP3 128", "audio", "128"))

    return options


async def download_ytdlp(url: str, kind: str = "video", height: str = "best"):
    """تحميل فيديو أو استخراج MP3 عبر yt-dlp.
    يعيد: (filepath, title, error, job_dir)"""
    job_dir = _make_job_dir()
    output_template = str(job_dir / "%(id)s.%(ext)s")

    if kind == "video":
        if HAS_FFMPEG:
            if height == "best":
                fmt_sel = "bestvideo+bestaudio/best"
            else:
                fmt_sel = (
                    f"bestvideo[height<={height}]+bestaudio/"
                    f"best[height<={height}]/best"
                )
        else:
            if height == "best":
                fmt_sel = "best"
            else:
                fmt_sel = f"best[height<={height}]/best"

        cmd = [
            "yt-dlp",
            "-f", fmt_sel,
            "--max-filesize", f"{MAX_FILE_SIZE_MB}M",
            "-o", output_template,
            "--no-playlist", "--no-warnings",
            "--socket-timeout", "30", "--retries", "3",
            "--http-chunk-size", "10485760",
            "--write-info-json",
        ]
        if HAS_FFMPEG:
            cmd.extend(["--merge-output-format", "mp4"])
    else:
        if not HAS_FFMPEG:
            _cleanup_job_dir(job_dir)
            return None, None, "استخراج MP3 غير متاح حالياً (ffmpeg غير مثبت).", None
        cmd = [
            "yt-dlp",
            "-x", "--audio-format", "mp3",
            "--audio-quality", f"{height}K",
            "--max-filesize", f"{MAX_FILE_SIZE_MB}M",
            "-o", output_template,
            "--no-playlist", "--no-warnings",
            "--socket-timeout", "30", "--retries", "3",
            "--write-info-json",
        ]

    # تمرير الرابط لـ yt-dlp (كان مفقوداً!)
    cmd.append(url)

    logger.info(f"yt-dlp: {kind} h={height} {url}")
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()
    out_text = stdout.decode("utf-8", errors="replace").strip()
    logger.info(f"yt-dlp: rc={returncode} err={err_text[:150]}")

    if returncode == 0:
        info = _read_info_json(job_dir)
        ext_hint = "mp4" if kind == "video" else "mp3"
        filepath = _find_downloaded_file(job_dir, ext_hint) or _find_downloaded_file(job_dir)
        if filepath:
            size_mb = Path(filepath).stat().st_size / (1024 * 1024)
            if size_mb > MAX_FILE_SIZE_MB:
                _cleanup_job_dir(job_dir)
                return None, None, f"الملف أكبر من حد تيليجرام ({MAX_FILE_SIZE_MB} ميجابايت).", None
            title = (info.get("title") if info else None) or Path(filepath).stem
            return filepath, title[:100], None, job_dir
        _cleanup_job_dir(job_dir)
        return None, None, "الملف لم يُحفظ — أعد المحاولة.", None

    _cleanup_job_dir(job_dir)
    actual_err = err_text or out_text or f"returncode={returncode}"
    return None, None, _categorize_error(actual_err), None


# ═══════════════════════════════════════════════════════════════
# TikTok: yt-dlp مع واجهة الهاتف + بديل tikwm
# ═══════════════════════════════════════════════════════════════
_BOT_HEADERS = {
    "User-Agent": (
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
    ),
    "Accept": "*/*",
    "Accept-Language": "en-US,en;q=0.5",
    "Connection": "keep-alive",
}


async def _http_get_json(api_url: str, timeout: int = 20) -> dict:
    req = urllib.request.Request(api_url, headers=_BOT_HEADERS)
    loop = asyncio.get_running_loop()
    raw = await loop.run_in_executor(
        None,
        lambda: urllib.request.urlopen(req, timeout=timeout).read().decode("utf-8"),
    )
    return json.loads(raw)


async def _download_tiktok_ytdlp(url: str, height: str = "best"):
    job_dir = _make_job_dir()
    output_template = str(job_dir / "tiktok_%(id)s.%(ext)s")

    if HAS_FFMPEG:
        fmt_sel = (
            "bestvideo+bestaudio/best"
            if height == "best"
            else f"bestvideo[height<={height}]+bestaudio/best[height<={height}]/best"
        )
    else:
        fmt_sel = "best" if height == "best" else f"best[height<={height}]/best"

    cmd = [
        "yt-dlp",
        "--no-playlist", "--no-warnings",
        "--socket-timeout", "30", "--retries", "3",
        "--http-chunk-size", "10485760",
        "--max-filesize", f"{MAX_FILE_SIZE_MB}M",
        "-o", output_template, "--write-info-json",
        "--extractor-args", "tiktok:api_hostname=api22-normal-cdn.tiktokv.com",
        "-f", fmt_sel,
    ]
    if HAS_FFMPEG:
        cmd.extend(["--merge-output-format", "mp4"])
    cmd.append(url)

    logger.info(f"TikTok yt-dlp: {url}")
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()

    if returncode == 0:
        info = _read_info_json(job_dir)
        filepath = _find_downloaded_file(job_dir, "mp4") or _find_downloaded_file(job_dir)
        if filepath:
            size_mb = Path(filepath).stat().st_size / (1024 * 1024)
            if size_mb <= MAX_FILE_SIZE_MB:
                title = (info.get("title") if info else None) or "TikTok"
                return filepath, title[:100], None, job_dir
            _cleanup_job_dir(job_dir)
            return None, None, f"TikTok: الحجم {size_mb:.1f}MB يتجاوز حد تيليجرام.", None
        _cleanup_job_dir(job_dir)
        return None, None, "yt-dlp: الملف لم يُحفظ.", None

    _cleanup_job_dir(job_dir)
    actual_err = err_text or f"rc={returncode}"
    return None, None, f"yt-dlp: {_categorize_error(actual_err)}", None


async def _download_tiktok_tikwm(url: str):
    job_dir = _make_job_dir()
    try:
        api_url = f"https://www.tikwm.com/api/?url={urllib.parse.quote(url, safe='')}&hd=1"
        data = await _http_get_json(api_url)

        if data.get("code") != 0 or not data.get("data"):
            _cleanup_job_dir(job_dir)
            return None, None, f"tikwm: {data.get('msg', 'فشل')}", None

        video_data = data["data"]
        title = (video_data.get("title") or "بدون عنوان")[:100]
        video_id = str(video_data.get("id") or "").strip()

        dl_headers = {**_BOT_HEADERS, "Referer": "https://www.tikwm.com/"}
        loop = asyncio.get_running_loop()

        # قائمة روابط مرشحة بالترتيب
        candidate_urls = []
        if video_id:
            candidate_urls.append(f"https://www.tikwm.com/video/media/hd/{video_id}.mp4")
        for key in ("hdplay", "play"):
            v_url = video_data.get(key)
            if v_url:
                if v_url.startswith("//"):
                    v_url = "https:" + v_url
                candidate_urls.append(v_url)

        for candidate in candidate_urls:
            filepath = job_dir / f"tiktok_{int(time.time())}.mp4"
            dl_req = urllib.request.Request(candidate, headers=dl_headers)
            try:
                await loop.run_in_executor(None, lambda r=dl_req, p=str(filepath): _download_file(r, p))
                if filepath.exists() and filepath.stat().st_size > 0:
                    size_mb = filepath.stat().st_size / (1024 * 1024)
                    if size_mb <= MAX_FILE_SIZE_MB:
                        return str(filepath), title, None, job_dir
                    _cleanup_job_dir(job_dir)
                    return None, None, f"TikTok: الحجم {size_mb:.1f}MB يتجاوز حد تيليجرام.", None
            except Exception as e:
                logger.warning(f"tikwm candidate failed: {e}")
            filepath.unlink(missing_ok=True)

        _cleanup_job_dir(job_dir)
        return None, None, "tikwm: فشل تحميل الفيديو.", None

    except Exception as e:
        logger.error(f"tikwm error: {e}", exc_info=True)
        _cleanup_job_dir(job_dir)
        return None, None, f"tikwm: {str(e)[:80]}", None


async def download_tiktok(url: str, height: str = "best"):
    errors = []
    fp, title, err, job_dir = await _download_tiktok_ytdlp(url, height)
    if fp:
        return fp, title, None, job_dir
    errors.append(err)
    fp, title, err, job_dir = await _download_tiktok_tikwm(url)
    if fp:
        return fp, title, None, job_dir
    errors.append(err)
    return None, None, "فشل تحميل TikTok:\n" + "\n".join(f"- {e}" for e in errors if e), None


async def download_media(url: str, kind: str = "video", height: str = "best"):
    """الواجهة الرئيسية للتحميل: (filepath, title, error, job_dir)."""
    if _is_tiktok(url) and kind == "video":
        return await download_tiktok(url, height)
    return await download_ytdlp(url, kind, height)


# ═══════════════ معالجات البوت ═══════════════
async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    name = _esc(user.first_name)
    await update.message.reply_text(
        f"سلام {name}! ⚡\n\n"
        "أرسل رابط فيديو وسأعرض لك الجودات المتاحة:\n"
        "🎬 فيديو بأي جودة · 🎧 صوت MP3\n\n"
        "<b>المنصات المدعومة:</b>\n"
        "YouTube, TikTok, Instagram, Twitter/X, Facebook,\n"
        "Dailymotion, Vimeo, Reddit, SoundCloud...\n\n"
        "<b>نظام المحاولات:</b>\n"
        "🎁 محاولة مجانية كل 24 ساعة\n"
        "🎬 بعد انتهائها، كل محاولة إضافية بمشاهدة إعلان\n\n"
        f"الحد الأقصى: {MAX_FILE_SIZE_MB} ميجابايت (حد تيليجرام الرسمي)\n\n"
        "/start — التعليمات\n"
        "/mystats — محاولاتك\n"
        "/stats — الإحصائيات (مسؤولين)",
        parse_mode=ParseMode.HTML,
    )


async def ping_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text("شغّال ✅")


async def mystats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    stats = load_stats()
    u = get_user(stats, str(update.effective_user.id))
    free_used = u.get("free_used_at")
    if _free_available(u):
        free_txt = "متاحة الآن 🎁"
    else:
        remaining_h = max(
            0.0,
            round((ATTEMPT_RESET_MS - (int(time.time() * 1000) - free_used)) / 3600000, 1),
        )
        free_txt = f"ستتجدد بعد {remaining_h} ساعة"
    await update.message.reply_text(
        f"📊 <b>محاولاتك</b>\n\n"
        f"المحاولة المجانية: {free_txt}\n"
        f"محاولات من الإعلانات: <b>{u.get('extra_attempts', 0)}</b>\n"
        f"الإجمالي المتاح: <b>{attempts_left(u)}</b>\n\n"
        f"تحميلاتك: {u.get('success', 0)} ناجحة · {u.get('fail', 0)} فاشلة\n"
        f"إعلانات مشاهدة: {u.get('ads_watched', 0)}",
        parse_mode=ParseMode.HTML,
    )


async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats.get("total_downloads", 0)
    unique = len(stats.get("users", {}))
    success = sum(u.get("success", 0) for u in stats.get("users", {}).values())
    fail = sum(u.get("fail", 0) for u in stats.get("users", {}).values())
    ads = sum(u.get("ads_watched", 0) for u in stats.get("users", {}).values())
    started = _esc(stats.get("started_at", "?")[:10])

    text = (
        f"📊 <b>إحصائيات</b>\n\n"
        f"التشغيل: <code>{started}</code>\n"
        f"التحميلات: <b>{total}</b>\n"
        f"ناجحة: <b>{success}</b> | فاشلة: <b>{fail}</b>\n"
        f"الإعلانات المشاهدة: <b>{ads}</b>\n"
        f"المستخدمون: <b>{unique}</b>"
    )
    await update.message.reply_text(text, parse_mode=ParseMode.HTML)


# ═══════════════ استقبال الرابط: تحليل + أزرار الجودة ═══════════════
async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    text = (update.message.text or "").strip()
    url_match = URL_PATTERN.search(text)

    if not url_match:
        await update.message.reply_text("⚠️ أرسل رابط فيديو صحيح.")
        return

    url = url_match.group(0).rstrip(".,);!؟")
    platform = detect_platform(url)
    status = await update.message.reply_text(
        f"🔍 {platform} — جاري تحليل الرابط...",
    )

    try:
        info = await analyze_url(url)
    except Exception as e:
        try:
            await status.edit_text(f"❌ فشل التحليل:\n{e}")
        except BadRequest:
            pass
        return

    title = str(info.get("title", "بدون عنوان"))[:80]
    duration = info.get("duration")
    dur_txt = ""
    if isinstance(duration, (int, float)) and duration > 0:
        m, s = divmod(int(duration), 60)
        dur_txt = f" ⏱ {m}:{s:02d}"

    options = build_format_buttons(info)
    if not options:
        try:
            await status.edit_text(
                f"❌ لا توجد صيغ تحت حد تيليجرام ({MAX_FILE_SIZE_MB}MB) لهذا الرابط.\n"
                "جرّب الرابط في تطبيق الويب (يدعم حتى 500MB)."
            )
        except BadRequest:
            pass
        return

    # تخزين التحليل للجلسة الحالية
    context.user_data["pending_url"] = url
    context.user_data["pending_title"] = title

    left = attempts_left(get_user(load_stats(), str(update.effective_user.id)))
    rows = [
        [InlineKeyboardButton(label, callback_data=f"fmt:{kind}:{param}")]
        for label, kind, param in options
    ]
    rows.append([InlineKeyboardButton(f"🎁 محاولاتك: {left}", callback_data="noop")])
    keyboard = InlineKeyboardMarkup(rows)

    await status.edit_text(
        f"🎬 <b>{_esc(title)}</b>{dur_txt}\n\nاختر الجودة:",
        parse_mode=ParseMode.HTML,
        reply_markup=keyboard,
    )


# ═══════════════ نظام الإعلانات: مشاهدة ← مكافأة ═══════════════
async def show_ad_offer(query):
    """عرض زر مشاهدة الإعلان عند نفاد المحاولات."""
    keyboard = InlineKeyboardMarkup([
        [InlineKeyboardButton("🎬 مشاهدة إعلان للحصول على محاولة", callback_data="watchad")],
        [InlineKeyboardButton("📊 محاولاتي", callback_data="mystats")],
    ])
    await query.edit_message_text(
        "🔒 لا توجد محاولات متاحة.\n\n"
        "🎁 محاولتك المجانية تتجدد كل 24 ساعة.\n"
        f"🎬 أو شاهد إعلاناً ({AD_DURATION_SEC} ثانية) واحصل على محاولة فوراً.",
        reply_markup=keyboard,
    )


async def on_watch_ad(update: Update, context: ContextTypes.DEFAULT_TYPE):
    """عدّاد مشاهدة الإعلان ثم منح المحاولة بعد انتهاء المدة."""
    query = update.callback_query

    if context.user_data.get("ad_in_progress"):
        await query.answer("هناك إعلان قيد العرض بالفعل، انتظر اكتماله.", show_alert=True)
        return

    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    ok, reason = can_watch_ad(u)
    if not ok:
        await query.answer(reason, show_alert=True)
        return

    await query.answer()
    context.user_data["ad_in_progress"] = True

    ad_kb = None
    if AD_URL:
        ad_kb = InlineKeyboardMarkup([
            [InlineKeyboardButton("📢 زيارة المُعلن — دعم الخدمة", url=AD_URL)],
        ])

    try:
        if ad_kb:
            await query.edit_message_text(
                f"🎬 <b>إعلان</b> — شاهد المُعلن وأبقَ هنا {AD_DURATION_SEC} ثانية...",
                parse_mode=ParseMode.HTML,
                reply_markup=ad_kb,
            )
        else:
            await query.edit_message_text(
                f"🎬 <b>إعلان تجريبي</b> — جاري العرض ({AD_DURATION_SEC} ثانية)...",
                parse_mode=ParseMode.HTML,
            )

        # عدّاد تنازلي مع تحديث الرسالة كل 5 ثوانٍ مع إبقاء زر المُعلن
        remaining = AD_DURATION_SEC
        while remaining > 0:
            step = min(5, remaining)
            await asyncio.sleep(step)
            remaining -= step
            if remaining > 0:
                try:
                    await query.edit_message_text(
                        f"🎬 <b>إعلان</b> — يكتمل بعد {remaining} ثانية...",
                        parse_mode=ParseMode.HTML,
                        reply_markup=ad_kb,
                    )
                except BadRequest:
                    pass

        # منح المكافأة بعد انتهاء العداد فعلياً
        stats = load_stats()
        u = get_user(stats, str(query.from_user.id))
        granted, grant_reason = grant_ad_reward(u)
        if not granted:
            await query.edit_message_text(f"⚠️ {_esc(grant_reason)}")
            return
        save_stats(stats)

        await query.edit_message_text(
            f"✅ <b>تم!</b>\n\n"
            f"مُنحت محاولة إضافية.\n"
            f"🎁 محاولاتك الآن: <b>{attempts_left(u)}</b>\n\n"
            f"أعد إرسال رابطك لبدء التحميل 👇",
            parse_mode=ParseMode.HTML,
        )
    finally:
        context.user_data["ad_in_progress"] = False


async def on_mystats_button(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer()
    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    await query.edit_message_text(
        f"📊 <b>محاولاتك</b>\n\n"
        f"المتاح الآن: <b>{attempts_left(u)}</b>\n"
        f"من الإعلانات: <b>{u.get('extra_attempts', 0)}</b>\n\n"
        f"أعد إرسال رابطك لبدء التحميل 👇",
        parse_mode=ParseMode.HTML,
    )


# ═══════════════ اختيار الجودة وبدء التحميل ═══════════════
async def on_format_pick(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    parts = (query.data or "").split(":", 2)
    if len(parts) != 3:
        await query.answer("خيار غير صالح.")
        return

    _, kind, param = parts
    await query.answer()

    url = context.user_data.get("pending_url")
    if not url:
        await query.edit_message_text("⏰ انتهت صلاحية الجلسة — أعد إرسال الرابط.")
        return

    # ═══ نظام المحاولات: فحص قبل بدء التحميل ═══
    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    if not has_attempt(u):
        await show_ad_offer(query)
        return
    consumed, consumed_kind, prev_free_used_at = consume_attempt(u)
    if not consumed:
        await show_ad_offer(query)
        return
    save_stats(stats)

    if kind == "audio":
        kind_txt = f"🎧 MP3 {param}"
    elif param == "best":
        kind_txt = "🎬 أفضل جودة"
    else:
        kind_txt = f"🎬 {param}p"

    status = await query.edit_message_text(f"{kind_txt}\n⏳ جاري التحميل...")

    filepath = None
    job_dir = None
    async with _dl_semaphore:
        filepath, title, error, job_dir = await download_media(url, kind, param)

    # فشل خارج عن إرادة المستخدم → استرجاع المحاولة
    if error:
        stats = load_stats()
        u = get_user(stats, str(query.from_user.id))
        refund_attempt(u, consumed_kind, prev_free_used_at)
        save_stats(stats)
        record_usage(
            query.from_user.id, query.from_user.username,
            query.from_user.first_name, False,
        )
        try:
            await status.edit_text(
                f"❌ <b>فشل التحميل:</b>\n{_esc(error)}\n\n✅ أُعيدت محاولتك.",
                parse_mode=ParseMode.HTML,
            )
        except BadRequest:
            pass
        _cleanup_job_dir(job_dir)
        return

    # ═══ الإرسال ═══
    try:
        cap = f"🎬 {title}\n{kind_txt}"
        size_mb = Path(filepath).stat().st_size / (1024 * 1024)
        if size_mb >= 1:
            cap += f"\n💾 {size_mb:.1f} MB"

        with open(filepath, "rb") as f:
            if kind == "audio":
                await context.bot.send_audio(
                    chat_id=query.message.chat_id,
                    audio=f,
                    title=title,
                    caption=cap[:1024],
                )
            else:
                await context.bot.send_video(
                    chat_id=query.message.chat_id,
                    video=f,
                    caption=cap[:1024],
                    supports_streaming=True,
                )

        # تسجيل النجاح فقط بعد اكتمال الإرسال
        record_usage(
            query.from_user.id, query.from_user.username,
            query.from_user.first_name, True,
        )

        # عرض المحاولات المتبقية بعد النجاح
        stats = load_stats()
        u = get_user(stats, str(query.from_user.id))
        extra_kb = InlineKeyboardMarkup([
            [InlineKeyboardButton(f"🎁 محاولاتك المتبقية: {attempts_left(u)}", callback_data="noop")],
            [InlineKeyboardButton("🎬 مشاهدة إعلان لمحاولة إضافية", callback_data="watchad")],
        ])
        try:
            await status.edit_text("✅ تم التحميل بنجاح!", reply_markup=extra_kb)
        except BadRequest:
            pass

    except Exception as e:
        err = str(e)
        logger.error(f"Send error: {err}")
        # استرجاع المحاولة عند فشل الإرسال
        stats = load_stats()
        u = get_user(stats, str(query.from_user.id))
        refund_attempt(u, consumed_kind, prev_free_used_at)
        save_stats(stats)
        record_usage(
            query.from_user.id, query.from_user.username,
            query.from_user.first_name, False,
        )
        msg = (
            f"❌ الفيديو أكبر من حد تيليجرام ({MAX_FILE_SIZE_MB}MB).\n\n✅ أُعيدت محاولتك."
            if "too large" in err.lower()
            else f"❌ خطأ إرسال: {err[:150]}\n\n✅ أُعيدت محاولتك."
        )
        try:
            await status.edit_text(msg)
        except BadRequest:
            pass
    finally:
        _cleanup_job_dir(job_dir)


async def on_noop(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    left = attempts_left(get_user(load_stats(), str(query.from_user.id)))
    await query.answer(f"محاولاتك: {left}")


async def error_handler(update, context):
    error = context.error
    if isinstance(error, Conflict):
        # السلوك كما كان: نتجاهل ونكمل. لكن نثبت المصدّر في السجل:
        # pid وhostname ووقت الحدوث ورقم التكرار،
        # فتظهر المقارنة مع سجلات POLLING START/STOPPED للحاويات الأخرى.
        global _conflict_count
        _conflict_count += 1
        logger.warning(
            "409 Conflict (occurrence %d) @ pid=%s host=%s time=%s — "
            "مستهلك آخر لنفس التوكن يطلب getUpdates الآن. "
            "إن حدث فقط حول وقت إعادة النشر فهو تداخل مؤقت بين الحاوية القديمة والجديدة (يزول وحده). "
            "إن استمر بعد اكتمال النشر: راجع سطر WEBHOOK INFO عند الإقلاع — "
            "السبب إما webhook نشط على التوكن أو عملية bot.py في حاوية/خدمة ثانية.",
            _conflict_count, PID, HOSTNAME, _utcnow(),
        )
        return
    if isinstance(error, BadRequest) and "message is not modified" in str(error).lower():
        return
    logger.error(f"Handler error: {error}", exc_info=error)


# ═══════════════════════════════════════════════════════════════
# الإقلاع
# ═══════════════════════════════════════════════════════════════
async def _post_init(application) -> None:
    """تشخيص الإقلاع الحاسم (قبل بدء أي getUpdates):
    1) من أنا؟ (username + id) وفي أي حاوية/PID؟
    2) هل يوجد webhook نشط على التوكن؟ — يُسجل حالته قبل أي تغيير
       لأنه السبب الأول لخطأ 409 مع getUpdates.
    3) يُحذف webhook إن وُجد (idempotent — بلا أثر إن لم يوجد)،
       و drop_pending_updates=True نفس دلالة run_polling الحالية.
    """
    me = await application.bot.get_me()
    wh = await application.bot.get_webhook_info()
    logger.info(
        "BOT IDENTITY: @%s (id=%s) | pid=%s | host=%s | time=%s",
        me.username, me.id, PID, HOSTNAME, _utcnow(),
    )
    if wh.url:
        logger.warning(
            "WEBHOOK ACTIVE: url=%s pending_updates=%s — هذا webhook هو مصدر 409 مع getUpdates. "
            "حذفه الآن تلقائياً — إن عاد لاحقاً فهو يُضبط من كود/خدمة خارجية يجب إيقافها.",
            wh.url, wh.pending_update_count,
        )
    else:
        logger.info(
            "WEBHOOK INFO: لا يوجد webhook على التوكن — أي 409 لاحق مصدره عملية getUpdates أخرى، لا webhook."
        )
    await application.bot.delete_webhook(drop_pending_updates=True)
    logger.info(
        "POLLING START pid=%s host=%s time=%s — دورة getUpdates واحدة فقط في هذه العملية (run_polling مُستدعى مرة واحدة تحت __main__).",
        PID, HOSTNAME, _utcnow(),
    )


async def _post_stop(application) -> None:
    """لحظة توقف التلقيّم فعلياً — مقارنة هذا الطابع مع POLLING START
    للحاوية الجديدة يقيس نافذة تداخل الحاويتين بدقة ثانية بثانية."""
    logger.info("POLLING STOPPED pid=%s host=%s time=%s", PID, HOSTNAME, _utcnow())


if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    logger.info(
        "BOT BOOT pid=%s host=%s time=%s flask_port=%d",
        PID, HOSTNAME, _utcnow(), port,
    )

    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)

    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask on port {port}", flush=True)

    print("[OK] Building bot v2...", flush=True)
    app = (
        Application.builder()
        .token(BOT_TOKEN)
        .connect_timeout(30)
        .read_timeout(60)
        .write_timeout(120)
        .post_init(_post_init)
        .post_stop(_post_stop)
        .build()
    )
    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("ping", ping_cmd))
    app.add_handler(CommandHandler("mystats", mystats_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(CallbackQueryHandler(on_format_pick, pattern=r"^fmt:"))
    app.add_handler(CallbackQueryHandler(on_watch_ad, pattern=r"^watchad$"))
    app.add_handler(CallbackQueryHandler(on_mystats_button, pattern=r"^mystats$"))
    app.add_handler(CallbackQueryHandler(on_noop, pattern=r"^noop$"))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)
    print("[OK] Starting polling...", flush=True)
    app.run_polling(drop_pending_updates=True)
    logger.info("BOT EXIT pid=%s host=%s time=%s — البوت توقف بنظام", PID, HOSTNAME, _utcnow())