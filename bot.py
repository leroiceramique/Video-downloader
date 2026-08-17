"""
Video Downloader Bot — Telegram bot for downloading videos from any platform.
Deployed on Render free tier (512MB RAM, no ffmpeg).

ROOT CAUSE FIXES (v4 — final):
1. TikTok: Uses tikwm.com API exclusively. yt-dlp CANNOT download TikTok
   from server IPs because TikTok serves JS challenge pages.
2. 409 Conflict: Uses drop_pending_updates=True + proper error handling.
   On Render, old instance takes ~5s to die during redeploy — unavoidable.
   The conflict resolves itself once old instance stops.
3. yt-dlp fallback: For non-TikTok, uses best[acodec!=none] when no ffmpeg
   to avoid selecting video-only streams that can't be merged.
4. Audio: Uses static-ffmpeg + yt-dlp post-processing to convert any audio
   download to real MP3 (best quality, V0).
"""

import os
import re
import json
import logging
import asyncio
import time
import shutil
import urllib.request
import urllib.parse
from pathlib import Path
from threading import Thread

# Add static_ffmpeg binaries to PATH BEFORE detecting ffmpeg
# This ensures ffmpeg is available even on systems without it installed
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
    filters,
    ContextTypes,
)
from telegram.constants import ParseMode
from telegram.error import Conflict

# ═══════════════════════════════════════════════════════════════
# Config
# ═══════════════════════════════════════════════════════════════
BOT_TOKEN = os.environ["BOT_TOKEN"]
ADMIN_IDS = json.loads(os.environ.get("ADMIN_IDS", "[]"))
STATS_FILE = Path("/tmp/bot_stats.json")
DOWNLOAD_DIR = Path("/tmp/downloads")
DOWNLOAD_DIR.mkdir(exist_ok=True)
MAX_FILE_SIZE_MB = 50
DOWNLOAD_TIMEOUT = 90  # seconds

# Detect ffmpeg at startup (after static_ffmpeg.add_paths())
HAS_FFMPEG = shutil.which("ffmpeg") is not None
print(f"[OK] static_ffmpeg paths added, ffmpeg={'FOUND' if HAS_FFMPEG else 'NOT FOUND'}", flush=True)

# Clean leftover files from previous runs
for f in DOWNLOAD_DIR.iterdir():
    try:
        f.unlink()
    except Exception:
        pass

# ═══════════════════════════════════════════════════════════════
# Logging
# ═══════════════════════════════════════════════════════════════
logging.basicConfig(
    format="%(asctime)s [%(levelname)s] %(message)s",
    level=logging.INFO,
)
logger = logging.getLogger(__name__)

# ═══════════════════════════════════════════════════════════════
# Flask health check
# ═══════════════════════════════════════════════════════════════
flask_app = Flask("")

@flask_app.route("/")
def health():
    return "OK", 200

# ═══════════════════════════════════════════════════════════════
# Concurrency control (512MB RAM — one download at a time)
# ═══════════════════════════════════════════════════════════════
_dl_semaphore = asyncio.Semaphore(1)

# ═══════════════════════════════════════════════════════════════
# URL store (short hex keys for callback_data 64-byte limit)
# ═══════════════════════════════════════════════════════════════
_url_store: dict[str, dict] = {}
_url_counter = 0


def store_url(url: str) -> str:
    global _url_counter
    _url_counter += 1
    key = f"{_url_counter:x}"
    _url_store[key] = {"url": url, "time": time.time()}
    _cleanup_url_store()
    return key


def get_url(key: str) -> str | None:
    entry = _url_store.get(key)
    if entry:
        entry["time"] = time.time()
    return entry["url"] if entry else None


def _cleanup_url_store(max_age=600, max_entries=500):
    now = time.time()
    expired = [k for k, v in _url_store.items() if now - v["time"] > max_age]
    for k in expired:
        del _url_store[k]
    if len(_url_store) > max_entries:
        sorted_keys = sorted(_url_store, key=lambda k: _url_store[k]["time"])
        for k in sorted_keys[: len(_url_store) - max_entries]:
            del _url_store[k]


# ═══════════════════════════════════════════════════════════════
# Stats
# ═══════════════════════════════════════════════════════════════
def load_stats() -> dict:
    if STATS_FILE.exists():
        try:
            return json.loads(STATS_FILE.read_text())
        except (json.JSONDecodeError, IOError):
            pass
    return {
        "total_downloads": 0,
        "users": {},
        "started_at": time.strftime("%Y-%m-%dT%H:%M:%SZ"),
    }


def save_stats(stats: dict):
    try:
        STATS_FILE.write_text(json.dumps(stats, ensure_ascii=False, indent=2))
    except Exception:
        pass


def record_usage(user_id: int, username: str | None, first_name: str | None, success: bool):
    stats = load_stats()
    uid = str(user_id)
    if uid not in stats["users"]:
        stats["users"][uid] = {
            "username": username or "",
            "first_name": first_name or "",
            "first_seen": time.strftime("%Y-%m-%dT%H:%M:%SZ"),
            "downloads": 0,
            "success": 0,
            "fail": 0,
        }
    stats["users"][uid]["downloads"] += 1
    if success:
        stats["users"][uid]["success"] += 1
    else:
        stats["users"][uid]["fail"] += 1
    stats["total_downloads"] += 1
    save_stats(stats)


# ═══════════════════════════════════════════════════════════════
# URL validation & platform detection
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
        ("dailymotion.com", None, "Dailymotion"),
        ("vimeo.com", None, "Vimeo"),
        ("reddit.com", None, "Reddit"),
        ("pinterest.com", None, "Pinterest"),
        ("snapchat.com", None, "Snapchat"),
    ]
    for p1, p2, name in platforms:
        if p1 in u or (p2 and p2 in u):
            return name
    return "أخرى"


def _is_tiktok(url: str) -> bool:
    u = url.lower()
    return "tiktok.com" in u or "vt.tiktok.com" in u


# ═══════════════════════════════════════════════════════════════
# TIKTOK: Multi-source download with fallback
#
# Strategy: Try multiple methods in order:
#   1. yt-dlp — now works because static-ffmpeg provides ffmpeg for
#      merging video+audio streams (previous failures were due to
#      missing ffmpeg → "format not available")
#   2. tikwm.com — external API, sometimes CDN blocks server IPs
#   3. tikwm with "play" (watermarked) fallback
# ═══════════════════════════════════════════════════════════════

_BOT_HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36",
    "Accept": "*/*",
    "Accept-Language": "en-US,en;q=0.5",
    "Connection": "keep-alive",
}


async def _http_get_json(api_url: str, headers: dict = None, timeout: int = 20) -> dict:
    """Make HTTP GET and parse JSON response. Returns dict or raises."""
    req = urllib.request.Request(api_url, headers=headers or _BOT_HEADERS)
    loop = asyncio.get_event_loop()
    raw = await loop.run_in_executor(
        None,
        lambda: urllib.request.urlopen(req, timeout=timeout).read().decode("utf-8")
    )
    return json.loads(raw)


def _download_tiktok_ytdlp_cmd(url: str, quality_name: str) -> list:
    """Build yt-dlp command specifically optimized for TikTok."""
    output_template = str(DOWNLOAD_DIR / "tiktok_%(id)s.%(ext)s")
    cmd = [
        "yt-dlp",
        "--no-playlist",
        "--no-warnings",
        "--socket-timeout", "30",
        "--retries", "3",
        "--http-chunk-size", "10485760",
        "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
        "-o", output_template,
        "--write-info-json",
    ]

    # TikTok-specific: force mobile API to avoid JS challenge
    cmd.extend(["--extractor-args", "tiktok:api_hostname=api22-normal-cdn.tiktokv.com"])

    # Format & quality
    if quality_name == "audio":
        cmd.extend(["-x", "--audio-format", "mp3", "--audio-quality", "0", "-f", "bestaudio"])
    elif quality_name == "medium":
        cmd.extend(["-f", "best[height<=480]/best[height<=720]/best"])
        if HAS_FFMPEG:
            cmd.append("--merge-output-format")
            cmd.append("mp4")
    else:  # best
        cmd.extend(["-f", "bestvideo+bestaudio/best"])
        if HAS_FFMPEG:
            cmd.append("--merge-output-format")
            cmd.append("mp4")

    cmd.append(url)
    return cmd


async def _download_tiktok_ytdlp(url: str, quality_name: str):
    """Source 1: yt-dlp with TikTok-specific options."""
    _clean_download_dir()

    cmd = _download_tiktok_ytdlp_cmd(url, quality_name)
    logger.info(f"TikTok yt-dlp cmd: {' '.join(cmd)}")

    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()
    out_text = stdout.decode("utf-8", errors="replace").strip()

    logger.info(f"TikTok yt-dlp: returncode={returncode}, stderr={err_text[:200]}, stdout={out_text[:200]}")

    if returncode == 0:
        info = _read_info_json()
        filepath = _find_downloaded_file(info)
        if filepath:
            title = info.get("title", "بدون عنوان")[:100]
            filesize = info.get("filesize") or info.get("filesize_approx") or 0
            size_mb = round(filesize / (1024 * 1024), 1) if filesize else None
            return filepath, title, size_mb, None
        return None, None, None, "yt-dlp: الملف لم يتم حفظه"

    # Show actual error for debugging
    actual_err = err_text or out_text or f"returncode={returncode}"
    logger.warning(f"TikTok yt-dlp failed: {actual_err[:200]}")
    return None, None, None, f"yt-dlp: {_categorize_error(err_text) if err_text else actual_err[:100]}"


async def _download_tiktok_tikwm(url: str, quality_name: str):
    """Source 2: tikwm.com API (download through tikwm proxy, not TikTok CDN)."""
    _clean_download_dir()

    try:
        is_audio = quality_name == "audio"

        # Get video info from API
        api_url = f"https://www.tikwm.com/api/?url={urllib.parse.quote(url)}&hd=1"
        data = await _http_get_json(api_url)

        if data.get("code") != 0 or not data.get("data"):
            return None, None, None, f"tikwm: {data.get('msg', 'فشل')}"

        video_data = data["data"]
        title = video_data.get("title", "بدون عنوان")[:100]
        video_id = video_data.get("id", "")

        # Download through tikwm proxy (avoids TikTok CDN 403)
        # tikwm can serve files through their own server
        if quality_name == "audio" and video_data.get("music"):
            # For audio, use the music URL
            video_url = video_data["music"]
            if video_url.startswith("//"):
                video_url = "https:" + video_url
            # Try direct CDN first
            ext = "mp3"
            filename = f"tiktok_{int(time.time())}.{ext}"
            filepath = DOWNLOAD_DIR / filename
            try:
                dl_headers = {**_BOT_HEADERS, "Referer": "https://www.tikwm.com/"}
                dl_req = urllib.request.Request(video_url, headers=dl_headers)
                loop = asyncio.get_event_loop()
                await loop.run_in_executor(None, lambda: _download_file(dl_req, str(filepath)))
                if filepath.exists() and filepath.stat().st_size > 0:
                    size_mb = round(filepath.stat().st_size / (1024 * 1024), 1)
                    if size_mb <= MAX_FILE_SIZE_MB:
                        return str(filepath), title, size_mb, None
            except Exception:
                pass
            filepath.unlink(missing_ok=True)
            return None, None, None, "tikwm: فشل تحميل الصوت"

        # For video: use tikwm's own download endpoint (proxy)
        # This downloads through tikwm's server, not TikTok CDN directly
        download_mode = "hd" if quality_name == "best" else "wm"
        proxy_url = f"https://www.tikwm.com/video/media/{download_mode}/{video_id}.mp4"

        ext = "mp4"
        filename = f"tiktok_{int(time.time())}.{ext}"
        filepath = DOWNLOAD_DIR / filename

        dl_headers = {**_BOT_HEADERS, "Referer": "https://www.tikwm.com/"}
        dl_req = urllib.request.Request(proxy_url, headers=dl_headers)

        loop = asyncio.get_event_loop()
        await loop.run_in_executor(None, lambda: _download_file(dl_req, str(filepath)))

        if not filepath.exists() or filepath.stat().st_size == 0:
            filepath.unlink(missing_ok=True)
            # Fallback: try direct CDN URL with hdplay
            video_url = video_data.get("hdplay") or video_data.get("play")
            if video_url:
                if video_url.startswith("//"):
                    video_url = "https:" + video_url
                filepath = DOWNLOAD_DIR / f"tiktok_{int(time.time())}.mp4"
                dl_req2 = urllib.request.Request(video_url, headers=dl_headers)
                try:
                    await loop.run_in_executor(None, lambda: _download_file(dl_req2, str(filepath)))
                except Exception:
                    pass
                if filepath.exists() and filepath.stat().st_size > 0:
                    size_mb = round(filepath.stat().st_size / (1024 * 1024), 1)
                    if size_mb <= MAX_FILE_SIZE_MB:
                        return str(filepath), title, size_mb, None
                filepath.unlink(missing_ok=True)
            return None, None, None, "tikwm: فشل تحميل الفيديو"

        size_mb = round(filepath.stat().st_size / (1024 * 1024), 1)
        if size_mb > MAX_FILE_SIZE_MB:
            filepath.unlink(missing_ok=True)
            return None, None, None, f"tikwm: أكبر من {MAX_FILE_SIZE_MB}MB"

        return str(filepath), title, size_mb, None

    except Exception as e:
        logger.error(f"tikwm error: {e}", exc_info=True)
        return None, None, None, f"tikwm: {str(e)[:80]}"


async def _download_tiktok(url: str, quality_name: str):
    """
    Download TikTok with multi-source fallback.
    Tries: yt-dlp → tikwm (hd) → tikwm (play/no watermark)
    Returns (filepath, title, size_mb, error_string).
    """
    errors = []

    # Source 1: yt-dlp (primary — works now with static-ffmpeg)
    logger.info("TikTok [1/2]: trying yt-dlp...")
    fp, title, size, err = await _download_tiktok_ytdlp(url, quality_name)
    if fp:
        return fp, title, size, None
    errors.append(err)
    logger.warning(f"TikTok yt-dlp failed: {err}")

    # Source 2: tikwm
    logger.info("TikTok [2/2]: trying tikwm.com...")
    fp, title, size, err = await _download_tiktok_tikwm(url, quality_name)
    if fp:
        return fp, title, size, None
    errors.append(err)
    logger.warning(f"TikTok tikwm failed: {err}")

    # All sources failed
    error_summary = "\n".join(f"- {e}" for e in errors if e)
    return None, None, None, f"فشل تحميل TikTok:\n{error_summary[:300]}"


def _download_file(req, filepath: str):
    """Download file from URL to filepath (blocking, runs in thread pool)."""
    with urllib.request.urlopen(req, timeout=60) as resp:
        with open(filepath, "wb") as f:
            while True:
                chunk = resp.read(1024 * 64)  # 64KB chunks
                if not chunk:
                    break
                f.write(chunk)


# ═══════════════════════════════════════════════════════════════
# YOUTUBE/TWITTER/OTHERS: yt-dlp with smart format selection
#
# Format selection strategy:
# - WITH ffmpeg: use "best" and let yt-dlp merge video+audio
# - WITHOUT ffmpeg: use "best[acodec!=none]" to select pre-muxed
#   formats that contain both video and audio, avoiding the
#   "format not available" error from failed merging.
# ═══════════════════════════════════════════════════════════════

def _get_formats(quality_name: str) -> list[str]:
    """Return format strings to try, in order of preference."""
    if quality_name == "best":
        if HAS_FFMPEG:
            return ["best", "bestvideo+bestaudio/best"]
        else:
            # No ffmpeg — must select pre-muxed formats
            return ["best[acodec!=none]", "best[acodec!=none][vcodec!=none]", "best"]
    elif quality_name == "medium":
        if HAS_FFMPEG:
            return ["best[height<=480]", "best[height<=720]", "best"]
        else:
            return [
                "best[acodec!=none][height<=480]",
                "best[acodec!=none][height<=720]",
                "best[acodec!=none]",
                "best",
            ]
    else:  # audio
        return ["bestaudio", "worstaudio"]


def _build_cmd(url: str, quality: str, quality_name: str = "best") -> list:
    output_template = str(DOWNLOAD_DIR / "%(id)s.%(ext)s")
    cmd = [
        "yt-dlp",
        "-f", quality,
        "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
        "-o", output_template,
        "--no-playlist",
        "--no-warnings",
        "--quiet",
        "--socket-timeout", "30",
        "--retries", "2",
        "--http-chunk-size", "10485760",
        "--write-info-json",
    ]
    # Audio mode: extract audio and convert to MP3 (best quality V0)
    if quality_name == "audio":
        cmd.extend([
            "-x",
            "--audio-format", "mp3",
            "--audio-quality", "0",  # 0 = best V0 (~245kbps)
        ])
    elif HAS_FFMPEG:
        cmd.extend(["--merge-output-format", "mp4"])
    cmd.append(url)
    return cmd


async def _run_ytdlp(cmd: list) -> tuple[int, bytes, bytes]:
    proc = await asyncio.create_subprocess_exec(
        *cmd,
        stdout=asyncio.subprocess.PIPE,
        stderr=asyncio.subprocess.PIPE,
    )
    try:
        stdout, stderr = await asyncio.wait_for(
            proc.communicate(), timeout=DOWNLOAD_TIMEOUT,
        )
    except asyncio.TimeoutError:
        logger.warning(f"Download timeout ({DOWNLOAD_TIMEOUT}s)")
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


async def download_video_ytdlp(url: str, quality_name: str):
    """Download non-TikTok videos using yt-dlp with multiple format attempts."""
    _clean_download_dir()

    formats = _get_formats(quality_name)
    last_err = ""

    for i, fmt in enumerate(formats):
        logger.info(f"yt-dlp attempt {i+1}/{len(formats)}: format='{fmt}'")
        cmd = _build_cmd(url, fmt, quality_name)
        returncode, stdout, stderr = await _run_ytdlp(cmd)
        err_text = stderr.decode("utf-8", errors="replace").strip()
        last_err = err_text

        if err_text == "TIMEOUT":
            return None, None, None, (
                f"انتهت مدة التحميل ({DOWNLOAD_TIMEOUT} ثانية).\n"
                "جرب جودة متوسطة أو صوت فقط."
            )

        if returncode == 0:
            break

        logger.warning(f"yt-dlp attempt {i+1} failed: {err_text[:200]}")
        _clean_download_dir()
    else:
        logger.error(f"All {len(formats)} yt-dlp attempts failed: {last_err[:300]}")
        return None, None, None, _categorize_error(last_err)

    info = _read_info_json()
    filepath = _find_downloaded_file(info)
    if not filepath:
        return None, None, None, "الملف لم يتم حفظه بشكل صحيح"

    title = info.get("title", "بدون عنوان")[:100]
    filesize = info.get("filesize") or info.get("filesize_approx") or 0
    filesize_mb = round(filesize / (1024 * 1024), 1) if filesize else None

    return filepath, title, filesize_mb, None


# ═══════════════════════════════════════════════════════════════
# Main download dispatcher
# ═══════════════════════════════════════════════════════════════

async def download_video(url: str, quality_name: str):
    """
    Download video — routes TikTok to tikwm.com API, everything else to yt-dlp.
    Returns (filepath, title, size_mb, error_string).
    """
    if _is_tiktok(url):
        logger.info(f"TikTok detected → using tikwm.com API")
        return await _download_tiktok(url, quality_name)
    else:
        logger.info(f"Standard platform → using yt-dlp (ffmpeg={'YES' if HAS_FFMPEG else 'NO'})")
        return await download_video_ytdlp(url, quality_name)


# ═══════════════════════════════════════════════════════════════
# Helpers
# ═══════════════════════════════════════════════════════════════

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


def _categorize_error(err_text: str) -> str:
    err_lower = err_text.lower()
    if "file too large" in err_lower or "max_filesize" in err_lower:
        return f"الفيديو أكبر من {MAX_FILE_SIZE_MB} ميجابايت. جرب جودة أقل."
    if "unsupported url" in err_lower:
        return "هذا الرابط غير مدعوم"
    if "video not found" in err_lower or "private video" in err_lower:
        return "الفيديو غير موجود أو خاص"
    if "no video formats" in err_lower:
        return "لا يوجد صيغ فيديو متاحة لهذا الرابط"
    if "no audio formats" in err_lower:
        return "لا يوجد صيغ صوت متاحة"
    if "ffmpeg not found" in err_lower:
        return "خطأ في دمج الصوت والصورة. جرب صوت فقط."
    if "georestriction" in err_lower:
        return "الفيديو غير متوفر في منطقتك"
    if "age restriction" in err_lower or "sign in" in err_lower:
        return "الفيديو مقيد العمر أو يتطلب تسجيل دخول"
    if "live stream" in err_lower:
        return "لا يمكن تحميل البث المباشر"
    if "format not available" in err_lower:
        return "الجودة المطلوبة غير متوفرة. جرب جودة أخرى."
    return f"خطأ في التحميل: {err_text[:120]}"


def _find_downloaded_file(info: dict) -> str | None:
    vid_id = info.get("id", "")
    ext = info.get("ext", "")
    if vid_id:
        for f in DOWNLOAD_DIR.iterdir():
            if vid_id in f.name and f.stat().st_size > 0 and not f.name.endswith(".info.json"):
                return str(f)
    if ext and vid_id:
        candidate = DOWNLOAD_DIR / f"{vid_id}.{ext}"
        if candidate.exists() and candidate.stat().st_size > 0:
            return str(candidate)
    try:
        files = sorted(
            [f for f in DOWNLOAD_DIR.iterdir() if not f.name.endswith(".info.json")],
            key=lambda f: f.stat().st_mtime,
            reverse=True,
        )
        for f in files:
            if f.stat().st_size > 0:
                return str(f)
    except Exception:
        pass
    return None


def _clean_download_dir():
    for f in DOWNLOAD_DIR.iterdir():
        try:
            f.unlink()
        except Exception:
            pass


# ═══════════════════════════════════════════════════════════════
# Bot handlers
# ═══════════════════════════════════════════════════════════════
async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    await update.message.reply_text(
        f"سلام {user.first_name}! ⚡\n\n"
        "ارسل لي رابط فيديو من اي منصة وارجعه لك بالجودة اللي تبيها.\n\n"
        "**المنصات المدعومة:**\n"
        "YouTube, Twitter/X, Instagram, TikTok, Facebook, Reddit, والمزيد\n\n"
        "**الحد الأقصى:** 50 ميجابايت\n\n"
        "**الأوامر:**\n"
        "/start — التعليمات\n"
        "/stats — الإحصائيات (مسؤولين فقط)\n"
        "/ping — فحص البوت",
        parse_mode=ParseMode.MARKDOWN,
    )


async def ping_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text("البوت شغّال! ✅")


async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("هذا الأمر للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats["total_downloads"]
    unique = len(stats["users"])
    success = sum(u["success"] for u in stats["users"].values())
    fail = sum(u["fail"] for u in stats["users"].values())
    started = stats.get("started_at", "?")[:10]

    text = (
        f"📊 **إحصائيات البوت**\n\n"
        f"تاريخ التشغيل: `{started}`\n"
        f"إجمالي الطلبات: **{total}**\n"
        f"ناجحة: **{success}** | فاشلة: **{fail}**\n"
        f"المستخدمون الفريدون: **{unique}**\n\n"
    )

    top = sorted(
        stats["users"].items(),
        key=lambda x: x[1]["downloads"],
        reverse=True,
    )[:10]
    if top:
        text += "**الأكثر نشاطاً:**\n"
        for i, (uid, d) in enumerate(top, 1):
            name = d.get("first_name") or d.get("username") or uid
            text += f"{i}. {name} — {d['downloads']} طلب ({d['success']}✅ {d['fail']}❌)\n"

    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)


async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    text = (update.message.text or "").strip()

    url_match = URL_PATTERN.search(text)
    if not url_match:
        await update.message.reply_text(
            "⚠️ الرجاء إرسال رابط فيديو صحيح.\n"
            "مثال: `https://www.youtube.com/watch?v=...`",
            parse_mode=ParseMode.MARKDOWN,
        )
        return

    url = url_match.group(0)
    platform = detect_platform(url)
    key = store_url(url)

    keyboard = [
        [
            InlineKeyboardButton(
                "🔴 أفضل جودة",
                callback_data=f"dl|best|{key}",
            )
        ],
        [
            InlineKeyboardButton(
                "🟢 متوسطة 480p",
                callback_data=f"dl|medium|{key}",
            ),
            InlineKeyboardButton(
                "🟡 صوت فقط",
                callback_data=f"dl|audio|{key}",
            ),
        ],
    ]

    await update.message.reply_text(
        f"🎬 **{platform}**\n\nاختر الجودة:⬇️",
        parse_mode=ParseMode.MARKDOWN,
        reply_markup=InlineKeyboardMarkup(keyboard),
    )


async def handle_callback(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer()

    parts = query.data.split("|", 2)
    if len(parts) != 3 or parts[0] != "dl":
        await query.edit_message_text("⚠️ خطأ في البيانات. حاول مرة أخرى.")
        return

    _, quality, key = parts

    msg_text = query.message.text or ""
    if "⏳" in msg_text or "جاري التحميل" in msg_text:
        return

    url = get_url(key)
    if not url:
        await query.edit_message_text(
            "⚠️ انتهت صلاحية الرابط.\n"
            "أعد إرسال الرابط وحاول مرة أخرى."
        )
        return

    if quality == "best":
        label = "🔴 أفضل جودة"
    elif quality == "medium":
        label = "🟢 جودة متوسطة"
    else:
        label = "🟡 صوت فقط"

    await query.edit_message_text(
        f"🎬 {detect_platform(url)} | {label}\n\n"
        f"⏳ جاري التحميل...\n"
        f"_قد يستغرق حتى {DOWNLOAD_TIMEOUT} ثانية_",
        parse_mode=ParseMode.MARKDOWN,
    )

    async with _dl_semaphore:
        filepath, title, size_mb, error = await download_video(url, quality)

    record_usage(
        query.from_user.id,
        query.from_user.username,
        query.from_user.first_name,
        error is None,
    )

    if error:
        await query.edit_message_text(
            f"❌ **فشل التحميل:**\n{error}",
            parse_mode=ParseMode.MARKDOWN,
        )
        _clean_download_dir()
        return

    video_msg = None
    try:
        cap = f"🎬 {title}"
        if size_mb:
            cap += f"\n💾 {size_mb} MB"

        with open(filepath, "rb") as f:
            if quality == "audio":
                video_msg = await context.bot.send_audio(
                    chat_id=query.message.chat_id,
                    audio=f,
                    title=title[:200],
                    caption=cap[:1024],
                )
            else:
                video_msg = await context.bot.send_video(
                    chat_id=query.message.chat_id,
                    video=f,
                    caption=cap[:1024],
                    supports_streaming=True,
                )

        try:
            await query.message.delete()
        except Exception:
            pass

        # Auto-delete video after 10 seconds (save disk space)
        if video_msg:
            async def _delete_after_delay():
                await asyncio.sleep(10)
                try:
                    await video_msg.delete()
                except Exception:
                    pass
            asyncio.create_task(_delete_after_delay())

    except Exception as e:
        err = str(e)
        logger.error(f"Send error: {err}")
        if "too large" in err.lower() or "file is too big" in err.lower():
            await query.edit_message_text(
                "❌ الفيديو أكبر من 50MB.\nجرب جودة متوسطة أو صوت فقط.",
                parse_mode=ParseMode.MARKDOWN,
            )
        else:
            await query.edit_message_text(
                f"❌ خطأ في الإرسال: {err[:150]}",
                parse_mode=ParseMode.MARKDOWN,
            )
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass


async def error_handler(update, context):
    """Handle all errors — including 409 Conflict gracefully."""
    error = context.error
    if isinstance(error, Conflict):
        # 409 Conflict: another bot instance is running.
        # This is NORMAL during Render redeploy — old instance dying.
        # It resolves itself within 5-10 seconds. Do NOT crash.
        logger.warning(f"409 Conflict detected — another instance running. "
                       f"This is normal during redeploy. Ignoring.")
        return
    logger.error(f"Handler error: {error}", exc_info=error)


# ═══════════════════════════════════════════════════════════════
# Startup
# ═══════════════════════════════════════════════════════════════
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    if HAS_FFMPEG:
        logger.info("ffmpeg: FOUND ✓")
    else:
        logger.warning("ffmpeg: NOT FOUND — using pre-muxed format selection")

    # Flask health check on separate thread
    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)

    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask health check on port {port}", flush=True)

    # Build and start bot
    print("[OK] Building bot...", flush=True)
    app = Application.builder().token(BOT_TOKEN).build()
    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("ping", ping_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(CallbackQueryHandler(handle_callback, pattern=r"^dl\|"))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)
    print("[OK] Handlers registered", flush=True)

    # drop_pending_updates=True: clears any updates that arrived
    # while the bot was down (prevents old messages from being processed)
    print("[OK] Starting polling (drop_pending_updates=True)...", flush=True)
    app.run_polling(drop_pending_updates=True)
