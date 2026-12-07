"""
Video Downloader Bot v2 — بوت تيليجرام لتحميل الفيديو والصوت من كل المنصات.

الجديد في النسخة الثانية:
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
import json
import time
import shutil
import logging
import asyncio
import urllib.request
import urllib.parse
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
BOT_TOKEN = os.environ["BOT_TOKEN"]
ADMIN_IDS = json.loads(os.environ.get("ADMIN_IDS", "[]"))

# ─── نظام المحاولات والإعلانات ───
ATTEMPT_RESET_MS = 24 * 60 * 60 * 1000  # تجدد المحاولة المجانية كل 24 ساعة
AD_DURATION_SEC = 15               # مدة عداد مشاهدة الإعلان
AD_MIN_INTERVAL_SEC = 20           # أقل فاصل بين إعلان ومكافأته (حماية)
AD_DAILY_CAP = 20                  # أقصى إعلانات يومياً لكل مستخدم
AD_URL = os.environ.get("AD_URL", "")  # رابط المُعلن الحقيقي (اختياري):
# عند وضع AD_URL يظهر زر «زيارة المُعلن» مع العداد، وهو جاهز لربط
# روابط Adsterra Smart Direct أو أي شبكة إعلانات لاحقاً.

# ─── حدود التحميل ───
# حد إرسال Bot API هو 50MB — حد رسمي من تيليجرام لا يتجاوز في البوت
MAX_FILE_SIZE_MB = 50
ANALYZE_TIMEOUT = 45
DOWNLOAD_TIMEOUT = 240

STATS_FILE = Path("/tmp/bot_stats.json")
DOWNLOAD_DIR = Path("/tmp/downloads")
DOWNLOAD_DIR.mkdir(exist_ok=True)

HAS_FFMPEG = shutil.which("ffmpeg") is not None
print(f"[OK] ffmpeg={'FOUND' if HAS_FFMPEG else 'NOT FOUND'}", flush=True)

for f in DOWNLOAD_DIR.iterdir():
    try:
        f.unlink()
    except Exception:
        pass

# ═══════════════════════════════════════════════════════════════
# السجلات
# ═══════════════════════════════════════════════════════════════
logging.basicConfig(
    format="%(asctime)s [%(levelname)s] %(message)s",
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
            return json.loads(STATS_FILE.read_text())
        except (json.JSONDecodeError, IOError):
            pass
    return _empty_stats()

def save_stats(stats: dict):
    try:
        STATS_FILE.write_text(json.dumps(stats, ensure_ascii=False, indent=2))
    except Exception:
        pass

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

def consume_attempt(u: dict) -> bool:
    if _free_available(u):
        u["free_used_at"] = int(time.time() * 1000)
        u["downloads"] += 1
        return True
    if u.get("extra_attempts", 0) > 0:
        u["extra_attempts"] -= 1
        u["downloads"] += 1
        return True
    return False

def refund_attempt(u: dict):
    """استرجاع المحاولة عند فشل خارق عن إرادة المستخدم."""
    u["extra_attempts"] += 1

def attempts_left(u: dict) -> int:
    return (1 if _free_available(u) else 0) + u.get("extra_attempts", 0)

def grant_ad_reward(u: dict) -> tuple[bool, str]:
    """منح محاولة بعد مشاهدة الإعلان — مع حماية من التلاعب."""
    now_ms = int(time.time() * 1000)
    if now_ms - u.get("last_ad_at", 0) < AD_MIN_INTERVAL_SEC * 1000:
        return False, "انتظر قليلاً بين كل إعلان ومكافأته."
    if u.get("ads_today", 0) >= AD_DAILY_CAP:
        return False, "بلغت الحد اليومي الأقصى للإعلانات."
    u["last_ad_at"] = now_ms
    u["ads_today"] = u.get("ads_today", 0) + 1
    u["ads_watched"] = u.get("ads_watched", 0) + 1
    u["extra_attempts"] += 1
    return True, ""

def record_usage(user_id: int, username: str | None, first_name: str | None, success: bool):
    stats = load_stats()
    u = get_user(stats, str(user_id))
    u["username"] = username or ""
    u["first_name"] = first_name or ""
    if success:
        u["success"] = u.get("success", 0) + 1
        stats["total_downloads"] += 1
    else:
        u["fail"] = u.get("fail", 0) + 1
    save_stats(stats)

# ═══════════════════════════════════════════════════════════════
# كشف المنصة والروابط
# ═══════════════════════════════════════════════════════════════
URL_PATTERN = re.compile(r"https?://\S+")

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

# ═══════════════════════════════════════════════════════════════
# أدوات مساعدة
# ═══════════════════════════════════════════════════════════════
def _clean_download_dir():
    for f in DOWNLOAD_DIR.iterdir():
        try:
            f.unlink()
        except Exception:
            pass

def _read_info_json() -> dict:
    try:
        for f in DOWNLOAD_DIR.iterdir():
            if f.name.endswith(".info.json"):
                data = json.loads(f.read_text())
                f.unlink(missing_ok=True)
                return data
    except Exception as e:
        logger.warning(f"Failed to read info.json: {e}")
    return {}

def _find_downloaded_file(ext_hint: str = "") -> str | None:
    try:
        files = sorted(
            [f for f in DOWNLOAD_DIR.iterdir()
             if not f.name.endswith(".info.json") and not f.name.endswith(".part")
             and f.stat().st_size > 0],
            key=lambda f: f.stat().st_mtime,
            reverse=True,
        )
        if ext_hint:
            for f in files:
                if f.suffix == f".{ext_hint}":
                    return str(f)
        return files[0] if files else None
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
    if "georestriction" in err_lower:
        return "الفيديو غير متوفر في منطقة الخادم."
    if "live" in err_lower:
        return "لا يمكن تحميل البث المباشر."
    if "no video formats" in err_lower or "no formats" in err_lower:
        return "لا توجد صيغ قابلة للتحميل لهذا الرابط."
    if "ffmpeg" in err_lower and "not found" in err_lower:
        return "خطأ في معالجة الصوت والصورة (ffmpeg)."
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
        err = stderr.decode("utf-8", errors="replace").strip() or stdout.decode("utf-8", errors="replace").strip()
        raise RuntimeError(_categorize_error(err or f"rc={returncode}"))
    return json.loads(stdout)

def build_format_buttons(info: dict) -> list[tuple[str, str, str]]:
    """استخراج الجودات المتاحة: (label, kind, param).
    يفلتر الجودات التي يتجاوز حجمها التقريبي حد تيليجرام."""
    duration = info.get("duration") or 0
    formats = info.get("formats") or []

    heights_seen = sorted(
        {f["height"] for f in formats
         if f.get("height") and f.get("vcodec") != "none"},
        reverse=True,
    )
    has_audio = any(f.get("acodec") and f.get("acodec") != "none" for f in formats)

    options: list[tuple[str, str, str]] = []
    # أفضل جودة متاحة تحت الحد
    if heights_seen:
        options.append(("⚡ أفضل جودة", "video", "best"))

    for h in heights_seen:
        # تقدير الحجم: أعلى معدل بت فيديو × المدة
        vbit = max((f.get("tbr") or 0) for f in formats
                   if f.get("height") == h) or 0
        est_mb = (vbit * duration * 1000) / 8 / (1024 * 1024) if duration else 0
        if est_mb > MAX_FILE_SIZE_MB * 0.95:
            continue
        options.append((f"🎬 {h}p", "video", str(h)))
        if len([o for o in options if o[1] == "video"]) >= 4:
            break

    if has_audio:
        options.append(("🎧 MP3 320", "audio", "320"))
        options.append(("🎧 MP3 128", "audio", "128"))

    return options

async def download_ytdlp(url: str, kind: str = "video", height: str = "best"):
    """تحميل فيديو أو استخراج MP3 عبر yt-dlp."""
    _clean_download_dir()

    output_template = str(DOWNLOAD_DIR / "%(id)s.%(ext)s")
    if kind == "video":
        if height == "best":
            fmt_sel = "bestvideo+bestaudio/best"
        else:
            fmt_sel = f"bestvideo[height<={height}]+bestaudio/best[height<={height}]/best[height<={height}]"
        cmd = [
            "yt-dlp",
            "-f", fmt_sel,
            "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
            "-o", output_template,
            "--no-playlist", "--no-warnings",
            "--socket-timeout", "30", "--retries", "3",
            "--http-chunk-size", "10485760",
            "--write-info-json",
            "--merge-output-format", "mp4",
        ]
    else:
        cmd = [
            "yt-dlp",
            "-x", "--audio-format", "mp3",
            "--audio-quality", f"{height}K",
            "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
            "-o", output_template,
            "--no-playlist", "--no-warnings",
            "--socket-timeout", "30", "--retries", "3",
            "--write-info-json",
        ]

    logger.info(f"yt-dlp: {kind} h={height} {url}")
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()
    out_text = stdout.decode("utf-8", errors="replace").strip()
    logger.info(f"yt-dlp: rc={returncode} err={err_text[:150]}")

    if returncode == 0:
        info = _read_info_json()
        ext_hint = "mp4" if kind == "video" else "mp3"
        filepath = _find_downloaded_file(ext_hint) or _find_downloaded_file()
        if filepath:
            title = (info.get("title") if info else None) or Path(filepath).stem
            return filepath, title[:100], None
        return None, None, "الملف لم يُحفظ — أعد المحاولة."

    actual_err = err_text or out_text or f"returncode={returncode}"
    return None, None, _categorize_error(actual_err)

# ═══════════════════════════════════════════════════════════════
# TikTok: yt-dlp مع واجهة الهاتف + بديل tikwm
# ═══════════════════════════════════════════════════════════════
_BOT_HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
    "Accept": "*/*",
    "Accept-Language": "en-US,en;q=0.5",
    "Connection": "keep-alive",
}

async def _http_get_json(api_url: str, timeout: int = 20) -> dict:
    req = urllib.request.Request(api_url, headers=_BOT_HEADERS)
    loop = asyncio.get_event_loop()
    raw = await loop.run_in_executor(
        None,
        lambda: urllib.request.urlopen(req, timeout=timeout).read().decode("utf-8")
    )
    return json.loads(raw)

async def _download_tiktok_ytdlp(url: str):
    _clean_download_dir()
    output_template = str(DOWNLOAD_DIR / "tiktok_%(id)s.%(ext)s")
    cmd = [
        "yt-dlp",
        "--no-playlist", "--no-warnings",
        "--socket-timeout", "30", "--retries", "3",
        "--http-chunk-size", "10485760",
        "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
        "-o", output_template, "--write-info-json",
        "--extractor-args", "tiktok:api_hostname=api22-normal-cdn.tiktokv.com",
        "-f", "bestvideo+bestaudio/best",
    ]
    if HAS_FFMPEG:
        cmd.extend(["--merge-output-format", "mp4"])
    cmd.append(url)

    logger.info(f"TikTok yt-dlp: {url}")
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()

    if returncode == 0:
        info = _read_info_json()
        filepath = _find_downloaded_file("mp4")
        if filepath:
            title = (info.get("title") if info else None) or "TikTok"
            return filepath, title[:100], None
        return None, None, "yt-dlp: الملف لم يُحفظ."

    actual_err = err_text or f"rc={returncode}"
    return None, None, f"yt-dlp: {_categorize_error(actual_err)}"

async def _download_tiktok_tikwm(url: str):
    _clean_download_dir()
    try:
        api_url = f"https://www.tikwm.com/api/?url={urllib.parse.quote(url)}&hd=1"
        data = await _http_get_json(api_url)

        if data.get("code") != 0 or not data.get("data"):
            return None, None, f"tikwm: {data.get('msg', 'فشل')}"

        video_data = data["data"]
        title = video_data.get("title", "بدون عنوان")[:100]
        video_id = video_data.get("id", "")

        proxy_url = f"https://www.tikwm.com/video/media/hd/{video_id}.mp4"
        filename = f"tiktok_{int(time.time())}.mp4"
        filepath = DOWNLOAD_DIR / filename

        dl_headers = {**_BOT_HEADERS, "Referer": "https://www.tikwm.com/"}
        dl_req = urllib.request.Request(proxy_url, headers=dl_headers)

        loop = asyncio.get_event_loop()
        await loop.run_in_executor(None, lambda: _download_file(dl_req, str(filepath)))

        if filepath.exists() and filepath.stat().st_size > 0:
            size_mb = filepath.stat().st_size / (1024 * 1024)
            if size_mb <= MAX_FILE_SIZE_MB:
                return str(filepath), title, None
            filepath.unlink(missing_ok=True)
            return None, None, f"TikTok: الحجم {round(size_mb)}MB يتجاوز حد تيليجرام."

        filepath.unlink(missing_ok=True)

        video_url = video_data.get("hdplay") or video_data.get("play")
        if video_url:
            if video_url.startswith("//"):
                video_url = "https:" + video_url
            filepath = DOWNLOAD_DIR / f"tiktok_{int(time.time())}.mp4"
            dl_req2 = urllib.request.Request(video_url, headers=dl_headers)
            try:
                await loop.run_in_executor(None, lambda: _download_file(dl_req2, str(filepath)))
                if filepath.exists() and filepath.stat().st_size > 0:
                    size_mb = filepath.stat().st_size / (1024 * 1024)
                    if size_mb <= MAX_FILE_SIZE_MB:
                        return str(filepath), title, None
            except Exception:
                pass
            filepath.unlink(missing_ok=True)

        return None, None, "tikwm: فشل تحميل الفيديو."

    except Exception as e:
        logger.error(f"tikwm error: {e}", exc_info=True)
        return None, None, f"tikwm: {str(e)[:80]}"

async def download_tiktok(url: str):
    errors = []
    fp, title, err = await _download_tiktok_ytdlp(url)
    if fp:
        return fp, title, None
    errors.append(err)
    fp, title, err = await _download_tiktok_tikwm(url)
    if fp:
        return fp, title, None
    errors.append(err)
    return None, None, "فشل تحميل TikTok:\n" + "\n".join(f"- {e}" for e in errors if e)

async def download_media(url: str, kind: str = "video", height: str = "best"):
    """الواجهة الرئيسية للتحميل: (filepath, title, error)."""
    if _is_tiktok(url):
        return await download_tiktok(url)
    return await download_ytdlp(url, kind, height)

# ═══════════════════════════════════════════════════════════════
# معالجات البوت
# ═══════════════════════════════════════════════════════════════
async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    await update.message.reply_text(
        f"سلام {user.first_name}! ⚡\n\n"
        "أرسل رابط فيديو وسأعرض لك الجودات المتاحة:\n"
        "🎬 فيديو بأي جودة · 🎧 صوت MP3\n\n"
        "*المنصات المدعومة:*\n"
        "YouTube, TikTok, Instagram, Twitter/X, Facebook,\n"
        "Dailymotion, Vimeo, Reddit, SoundCloud...\n\n"
        "*نظام المحاولات:*\n"
        "🎁 محاولة مجانية كل 24 ساعة\n"
        "🎬 بعد انتهائها، كل محاولة إضافية بمشاهدة إعلان\n\n"
        f"الحد الأقصى: {MAX_FILE_SIZE_MB} ميجابايت (حد تيليجرام الرسمي)\n\n"
        "/start — التعليمات\n"
        "/mystats — محاولاتك\n"
        "/stats — الإحصائيات (مسؤولين)",
        parse_mode=ParseMode.MARKDOWN,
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
        remaining_h = round((ATTEMPT_RESET_MS - (int(time.time() * 1000) - free_used)) / 3600000, 1)
        free_txt = f"ستتجدد بعد {remaining_h} ساعة"
    await update.message.reply_text(
        f"📊 *محاولاتك*\n\n"
        f"المحاولة المجانية: {free_txt}\n"
        f"محاولات من الإعلانات: *{u.get('extra_attempts', 0)}*\n"
        f"الإجمالي المتاح: *{attempts_left(u)}*\n\n"
        f"تحميلاتك: {u.get('success', 0)} ناجحة · {u.get('fail', 0)} فاشلة\n"
        f"إعلانات مشاهدة: {u.get('ads_watched', 0)}",
        parse_mode=ParseMode.MARKDOWN,
    )

async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats["total_downloads"]
    unique = len(stats["users"])
    success = sum(u.get("success", 0) for u in stats["users"].values())
    fail = sum(u.get("fail", 0) for u in stats["users"].values())
    ads = sum(u.get("ads_watched", 0) for u in stats["users"].values())
    started = stats.get("started_at", "?")[:10]

    text = (
        f"📊 *إحصائيات*\n\n"
        f"التشغيل: `{started}`\n"
        f"التحميلات: *{total}*\n"
        f"ناجحة: *{success}* | فاشلة: *{fail}*\n"
        f"الإعلانات المشاهدة: *{ads}*\n"
        f"المستخدمون: *{unique}*"
    )
    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)

# ═══════════════ استقبال الرابط: تحليل + أزرار الجودة ═══════════════

async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    text = (update.message.text or "").strip()
    url_match = URL_PATTERN.search(text)

    if not url_match:
        await update.message.reply_text("⚠️ أرسل رابط فيديو صحيح.")
        return

    url = url_match.group(0)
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
                "❌ لا توجد صيغ تحت حد تيليجرام (50MB) لهذا الرابط.\n"
                "جرّب الرابط في تطبيق الويب (يدعم حتى 500MB)."
            )
        except BadRequest:
            pass
        return

    # تخزين التحليل للجلسة الحالية
    context.user_data["pending_url"] = url
    context.user_data["pending_title"] = title

    rows = [[InlineKeyboardButton(label, callback_data=f"fmt:{kind}:{param}")]
            for label, kind, param in options]
    rows.append([InlineKeyboardButton(
        f"🎁 محاولاتك: {attempts_left(get_user(load_stats(), str(update.effective_user.id)))}",
        callback_data="noop")])
    keyboard = InlineKeyboardMarkup(rows)

    await status.edit_text(
        f"🎬 *{title}*{dur_txt}\n\nاختر الجودة:",
        parse_mode=ParseMode.MARKDOWN,
        reply_markup=keyboard,
    )

# ═══════════════ نظام الإعلانات: مشاهدة ← مكافأة ═══════════════

async def show_ad_offer(query, u: dict):
    """عرض زر مشاهدة الإعلان عند نفاد المحاولات."""
    keyboard = InlineKeyboardMarkup([
        [InlineKeyboardButton("🎬 مشاهدة إعلان للحصول على محاولة",
                              callback_data="watchad")],
        [InlineKeyboardButton("📊 محاولاتي", callback_data="mystats")],
    ])
    await query.edit_message_text(
        "🔒 لا توجد محاولات متاحة.\n\n"
        "🎁 محاولتك المجانية تتجدد كل 24 ساعة.\n"
        f"🎬 أو شاهد إعلاناً ({AD_DURATION_SEC} ثانية) واحصل على محاولة فوراً.",
        reply_markup=keyboard,
    )

async def on_watch_ad(update: Update, context: ContextTypes.DEFAULT_TYPE):
    """عدّاد مشاهدة الإعلان ثم منح المحاولة."""
    query = update.callback_query
    await query.answer()

    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))

    ok, reason = grant_ad_reward(u)
    if not ok:
        await query.answer(reason, show_alert=True)
        return
    save_stats(stats)

    if AD_URL:
        ad_kb = InlineKeyboardMarkup([
            [InlineKeyboardButton("📢 زيارة المُعلن — دعم الخدمة", url=AD_URL)],
        ])
        await query.edit_message_text(
            f"🎬 *إعلان* — شاهد المُعلن وأبقَ هنا {AD_DURATION_SEC} ثانية...",
            parse_mode=ParseMode.MARKDOWN,
            reply_markup=ad_kb,
        )
    else:
        await query.edit_message_text(
            f"🎬 *إعلان تجريبي* — جاري العرض ({AD_DURATION_SEC} ثانية)...",
            parse_mode=ParseMode.MARKDOWN,
        )

    # عدّاد تنازلي مع تحديث الرسالة كل 5 ثوانٍ
    remaining = AD_DURATION_SEC
    while remaining > 0:
        await asyncio.sleep(min(5, remaining))
        remaining -= 5
        if remaining > 0:
            try:
                await query.edit_message_text(
                    f"🎬 *إعلان* — اكتمل بعد {remaining} ثانية...",
                    parse_mode=ParseMode.MARKDOWN,
                )
            except BadRequest:
                pass

    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    await query.edit_message_text(
        f"✅ *تم!*\n\n"
        f"منحك محاولة إضافية.\n"
        f"🎁 محاولاتك الآن: *{attempts_left(u)}*\n\n"
        f"أعد إرسال رابطك لبدء التحميل 👇",
        parse_mode=ParseMode.MARKDOWN,
    )

async def on_mystats_button(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer()
    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    await query.edit_message_text(
        f"📊 *محاولاتك*\n\n"
        f"المتاح الآن: *{attempts_left(u)}*\n"
        f"من الإعلانات: *{u.get('extra_attempts', 0)}*\n\n"
        f"أعد إرسال رابطك لبدء التحميل 👇",
        parse_mode=ParseMode.MARKDOWN,
    )

# ═══════════════ اختيار الجودة وبدء التحميل ═══════════════

async def on_format_pick(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    _, kind, param = query.data.split(":", 2)

    if kind == "noop":
        await query.answer(f"محاولاتك: {attempts_left(get_user(load_stats(), str(query.from_user.id)))}")
        return

    await query.answer()

    url = context.user_data.get("pending_url")
    if not url:
        await query.edit_message_text("⏰ انتهت صلاحية الجلسة — أعد إرسال الرابط.")
        return

    # ═══ نظام المحاولات: فحص قبل بدء التحميل ═══
    stats = load_stats()
    u = get_user(stats, str(query.from_user.id))
    if not has_attempt(u):
        await show_ad_offer(query, u)
        return
    consume_attempt(u)
    save_stats(stats)

    if kind == "audio":
        kind_txt = f"🎧 MP3 {param}"
    elif param == "best":
        kind_txt = "🎬 أفضل جودة"
    else:
        kind_txt = f"🎬 {param}p"

    status = await query.edit_message_text(
        f"{kind_txt}\n⏳ جاري التحميل...",
    )

    async with _dl_semaphore:
        filepath, title, error = await download_media(url, kind, param)

    # فشل خارق عن إرادة المستخدم → استرجاع المحاولة
    if error:
        stats = load_stats()
        u = get_user(stats, str(query.from_user.id))
        refund_attempt(u)
        save_stats(stats)
        record_usage(query.from_user.id, query.from_user.username,
                     query.from_user.first_name, False)
        try:
            await status.edit_text(
                f"❌ *فشل التحميل:*\n{error}\n\n✅ أُعيدت محاولتك.",
                parse_mode=ParseMode.MARKDOWN,
            )
        except BadRequest:
            pass
        _clean_download_dir()
        return

    record_usage(query.from_user.id, query.from_user.username,
                 query.from_user.first_name, True)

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
        msg = ("❌ الفيديو أكبر من حد تيليجرام (50MB)."
               if "too large" in err.lower() else f"❌ خطأ إرسال: {err[:150]}")
        try:
            await status.edit_text(msg)
        except BadRequest:
            pass
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass

async def on_noop(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer(f"محاولاتك: {attempts_left(get_user(load_stats(), str(query.from_user.id)))}")

async def error_handler(update, context):
    error = context.error
    if isinstance(error, Conflict):
        logger.warning("409 Conflict — normal during redeploy. Ignoring.")
        return
    logger.error(f"Handler error: {error}", exc_info=error)

# ═══════════════════════════════════════════════════════════════
# الإقلاع
# ═══════════════════════════════════════════════════════════════
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)

    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask on port {port}", flush=True)

    print("[OK] Building bot v2...", flush=True)
    app = Application.builder().token(BOT_TOKEN).build()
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
