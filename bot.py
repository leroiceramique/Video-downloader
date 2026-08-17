"""
Video Downloader Bot — Telegram bot for downloading videos from any platform.
Deployed on Render free tier (512MB RAM).

Simple flow: send link → bot downloads best quality → sends video back.
No quality buttons, no callbacks.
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
try:
    import static_ffmpeg
    static_ffmpeg.add_paths()
    print("[OK] static_ffmpeg paths added", flush=True)
except Exception as e:
    print(f"[WARN] static_ffmpeg failed (non-critical): {e}", flush=True)

from flask import Flask
from telegram import Update
from telegram.ext import (
    Application,
    CommandHandler,
    MessageHandler,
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
DOWNLOAD_TIMEOUT = 120

HAS_FFMPEG = shutil.which("ffmpeg") is not None
print(f"[OK] ffmpeg={'FOUND' if HAS_FFMPEG else 'NOT FOUND'}", flush=True)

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
# Concurrency control
# ═══════════════════════════════════════════════════════════════
_dl_semaphore = asyncio.Semaphore(1)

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
# URL detection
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
# Helpers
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

def _categorize_error(err_text: str) -> str:
    err_lower = err_text.lower()
    if "file too large" in err_lower or "max_filesize" in err_lower:
        return f"الفيديو أكبر من {MAX_FILE_SIZE_MB} ميجابايت."
    if "unsupported url" in err_lower:
        return "هذا الرابط غير مدعوم."
    if "video not found" in err_lower or "private video" in err_lower:
        return "الفيديو غير موجود أو خاص."
    if "no video formats" in err_lower:
        return "لا يوجد صيغ فيديو متاحة لهذا الرابط."
    if "ffmpeg not found" in err_lower:
        return "خطأ في دمج الصوت والصورة."
    if "georestriction" in err_lower:
        return "الفيديو غير متوفر في منطقتك."
    if "age restriction" in err_lower or "sign in" in err_lower:
        return "الفيديو مقيد العمر أو يتطلب تسجيل دخول."
    if "live stream" in err_lower:
        return "لا يمكن تحميل البث المباشر."
    if "format not available" in err_lower:
        return "الجودة غير متوفرة."
    return f"خطأ: {err_text[:120]}"

def _download_file(req, filepath: str):
    """Download file from URL to filepath (blocking)."""
    with urllib.request.urlopen(req, timeout=60) as resp:
        with open(filepath, "wb") as f:
            while True:
                chunk = resp.read(1024 * 64)
                if not chunk:
                    break
                f.write(chunk)

# ═══════════════════════════════════════════════════════════════
# yt-dlp engine (YouTube, Twitter, Instagram, etc.)
# ═══════════════════════════════════════════════════════════════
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

async def download_ytdlp(url: str):
    """Download using yt-dlp — best video quality."""
    _clean_download_dir()

    output_template = str(DOWNLOAD_DIR / "%(id)s.%(ext)s")
    cmd = [
        "yt-dlp",
        "-f", "bestvideo+bestaudio/best",
        "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
        "-o", output_template,
        "--no-playlist",
        "--no-warnings",
        "--socket-timeout", "30",
        "--retries", "3",
        "--http-chunk-size", "10485760",
        "--write-info-json",
        "--merge-output-format", "mp4",
    ]

    logger.info(f"yt-dlp: downloading {url}")
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()
    out_text = stdout.decode("utf-8", errors="replace").strip()
    logger.info(f"yt-dlp: rc={returncode} err={err_text[:200]} out={out_text[:200]}")

    if returncode == 0:
        info = _read_info_json()
        filepath = _find_downloaded_file(info)
        if filepath:
            title = info.get("title", "بدون عنوان")[:100]
            filesize = info.get("filesize") or info.get("filesize_approx") or 0
            size_mb = round(filesize / (1024 * 1024), 1) if filesize else None
            return filepath, title, size_mb, None
        return None, None, None, "الملف لم يتم حفظ."

    actual_err = err_text or out_text or f"returncode={returncode}"
    return None, None, None, _categorize_error(actual_err)

# ═══════════════════════════════════════════════════════════════
# TikTok: yt-dlp with mobile API + tikwm fallback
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
    """TikTok via yt-dlp with mobile API."""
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
    out_text = stdout.decode("utf-8", errors="replace").strip()
    logger.info(f"TikTok yt-dlp: rc={returncode} err={err_text[:200]}")

    if returncode == 0:
        info = _read_info_json()
        filepath = _find_downloaded_file(info)
        if filepath:
            title = info.get("title", "بدون عنوان")[:100]
            filesize = info.get("filesize") or info.get("filesize_approx") or 0
            size_mb = round(filesize / (1024 * 1024), 1) if filesize else None
            return filepath, title, size_mb, None
        return None, None, None, "yt-dlp: الملف لم يتم حفظ."

    actual_err = err_text or out_text or f"rc={returncode}"
    return None, None, None, f"yt-dlp: {_categorize_error(actual_err) if err_text else actual_err[:80]}"

async def _download_tiktok_tikwm(url: str):
    """TikTok via tikwm.com proxy."""
    _clean_download_dir()

    try:
        api_url = f"https://www.tikwm.com/api/?url={urllib.parse.quote(url)}&hd=1"
        data = await _http_get_json(api_url)

        if data.get("code") != 0 or not data.get("data"):
            return None, None, None, f"tikwm: {data.get('msg', 'فشل')}"

        video_data = data["data"]
        title = video_data.get("title", "بدون عنوان")[:100]
        video_id = video_data.get("id", "")

        # Use tikwm proxy endpoint (avoids TikTok CDN 403)
        proxy_url = f"https://www.tikwm.com/video/media/hd/{video_id}.mp4"
        filename = f"tiktok_{int(time.time())}.mp4"
        filepath = DOWNLOAD_DIR / filename

        dl_headers = {**_BOT_HEADERS, "Referer": "https://www.tikwm.com/"}
        dl_req = urllib.request.Request(proxy_url, headers=dl_headers)

        loop = asyncio.get_event_loop()
        await loop.run_in_executor(None, lambda: _download_file(dl_req, str(filepath)))

        if filepath.exists() and filepath.stat().st_size > 0:
            size_mb = round(filepath.stat().st_size / (1024 * 1024), 1)
            if size_mb <= MAX_FILE_SIZE_MB:
                return str(filepath), title, size_mb, None

        filepath.unlink(missing_ok=True)

        # Fallback: try direct CDN
        video_url = video_data.get("hdplay") or video_data.get("play")
        if video_url:
            if video_url.startswith("//"):
                video_url = "https:" + video_url
            filepath = DOWNLOAD_DIR / f"tiktok_{int(time.time())}.mp4"
            dl_req2 = urllib.request.Request(video_url, headers=dl_headers)
            try:
                await loop.run_in_executor(None, lambda: _download_file(dl_req2, str(filepath)))
                if filepath.exists() and filepath.stat().st_size > 0:
                    size_mb = round(filepath.stat().st_size / (1024 * 1024), 1)
                    if size_mb <= MAX_FILE_SIZE_MB:
                        return str(filepath), title, size_mb, None
            except Exception:
                pass
            filepath.unlink(missing_ok=True)

        return None, None, None, "tikwm: فشل تحميل الفيديو."

    except Exception as e:
        logger.error(f"tikwm error: {e}", exc_info=True)
        return None, None, None, f"tikwm: {str(e)[:80]}"

async def download_tiktok(url: str):
    """Download TikTok: try yt-dlp first, then tikwm."""
    errors = []

    fp, title, size, err = await _download_tiktok_ytdlp(url)
    if fp:
        return fp, title, size, None
    errors.append(err)

    fp, title, size, err = await _download_tiktok_tikwm(url)
    if fp:
        return fp, title, size, None
    errors.append(err)

    return None, None, None, "فشل تحميل TikTok:\n" + "\n".join(f"- {e}" for e in errors if e)

# ═══════════════════════════════════════════════════════════════
# Main download dispatcher
# ═══════════════════════════════════════════════════════════════
async def download_video(url: str):
    """Download video in best quality. Returns (filepath, title, size_mb, error)."""
    if _is_tiktok(url):
        return await download_tiktok(url)
    return await download_ytdlp(url)

# ═══════════════════════════════════════════════════════════════
# Bot handlers
# ═══════════════════════════════════════════════════════════════
async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    await update.message.reply_text(
        f"سلام {user.first_name}! ⚡\n\n"
        "ارسل رابط فيديو وأنا أرجعه لك.\n\n"
        "المنصات المدعومة:\n"
        "YouTube, Twitter/X, Instagram, TikTok, Facebook, Reddit...\n\n"
        "الحد الأقصى: 50 ميجابايت\n\n"
        "/start — التعليمات\n"
        "/stats — الإحصائيات (مسؤولين)",
        parse_mode=ParseMode.MARKDOWN,
    )

async def ping_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text("شغّال ✅")

async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats["total_downloads"]
    unique = len(stats["users"])
    success = sum(u["success"] for u in stats["users"].values())
    fail = sum(u["fail"] for u in stats["users"].values())
    started = stats.get("started_at", "?")[:10]

    text = (
        f"📊 **إحصائيات**\n\n"
        f"التشغيل: `{started}`\n"
        f"الطلبات: **{total}**\n"
        f"ناجحة: **{success}** | فاشلة: **{fail}**\n"
        f"المستخدمون: **{unique}**"
    )
    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)

async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    text = (update.message.text or "").strip()
    url_match = URL_PATTERN.search(text)

    if not url_match:
        await update.message.reply_text(
            "⚠️ ارسل رابط فيديو صحيح.",
            parse_mode=ParseMode.MARKDOWN,
        )
        return

    url = url_match.group(0)
    platform = detect_platform(url)

    status_msg = await update.message.reply_text(
        f"🎬 {platform}\n\n⏳ جاري التحميل...",
        parse_mode=ParseMode.MARKDOWN,
    )

    async with _dl_semaphore:
        filepath, title, size_mb, error = await download_video(url)

    record_usage(
        update.effective_user.id,
        update.effective_user.username,
        update.effective_user.first_name,
        error is None,
    )

    if error:
        try:
            await status_msg.edit_text(
                f"❌ **فشل التحميل:**\n{error}",
                parse_mode=ParseMode.MARKDOWN,
            )
        except Exception:
            pass
        _clean_download_dir()
        return

    video_msg = None
    try:
        cap = f"🎬 {title}"
        if size_mb:
            cap += f"\n💾 {size_mb} MB"

        with open(filepath, "rb") as f:
            video_msg = await context.bot.send_video(
                chat_id=update.effective_chat.id,
                video=f,
                caption=cap[:1024],
                supports_streaming=True,
            )

        try:
            await status_msg.delete()
        except Exception:
            pass

        # Auto-delete after 10s
        if video_msg:
            async def _delete_after():
                await asyncio.sleep(10)
                try:
                    await video_msg.delete()
                except Exception:
                    pass
            asyncio.create_task(_delete_after())

    except Exception as e:
        err = str(e)
        logger.error(f"Send error: {err}")
        try:
            if "too large" in err.lower():
                await status_msg.edit_text(
                    "❌ الفيديو أكبر من 50MB.",
                    parse_mode=ParseMode.MARKDOWN,
                )
            else:
                await status_msg.edit_text(
                    f"❌ خطأ: {err[:150]}",
                    parse_mode=ParseMode.MARKDOWN,
                )
        except Exception:
            pass
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass

async def error_handler(update, context):
    error = context.error
    if isinstance(error, Conflict):
        logger.warning("409 Conflict — normal during redeploy. Ignoring.")
        return
    logger.error(f"Handler error: {error}", exc_info=error)

# ═══════════════════════════════════════════════════════════════
# Startup
# ═══════════════════════════════════════════════════════════════
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)

    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask on port {port}", flush=True)

    print("[OK] Building bot...", flush=True)
    app = Application.builder().token(BOT_TOKEN).build()
    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("ping", ping_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)
    print("[OK] Starting polling...", flush=True)
    app.run_polling(drop_pending_updates=True)
