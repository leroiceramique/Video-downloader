import os
import re
import json
import logging
import asyncio
import time
from pathlib import Path
from threading import Thread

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

# Clean leftover files from previous runs / crashes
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
# Flask health check (Render requirement)
# ═══════════════════════════════════════════════════════════════
flask_app = Flask("")

@flask_app.route("/")
def health():
    return "OK", 200

# ═══════════════════════════════════════════════════════════════
# Concurrency control — only 1 download at a time (512MB RAM)
# ═══════════════════════════════════════════════════════════════
_dl_semaphore = asyncio.Semaphore(1)

# ═══════════════════════════════════════════════════════════════
# URL store — fixes Telegram callback_data 64-byte limit
# Telegram rejects callback_data > 64 bytes, so we store URLs
# in memory and pass a short hex key in the callback.
# ═══════════════════════════════════════════════════════════════
_url_store: dict[str, dict] = {}
_url_counter = 0


def store_url(url: str) -> str:
    """Store URL, return short hex key for callback_data."""
    global _url_counter
    _url_counter += 1
    key = f"{_url_counter:x}"  # 1, 2, 3, ... a, b, c, ...
    _url_store[key] = {"url": url, "time": time.time()}
    _cleanup_url_store()
    return key


def get_url(key: str) -> str | None:
    entry = _url_store.get(key)
    if entry:
        entry["time"] = time.time()  # refresh on access
    return entry["url"] if entry else None


def _cleanup_url_store(max_age=600, max_entries=500):
    """Remove old/stale entries to prevent memory leaks."""
    now = time.time()
    expired = [k for k, v in _url_store.items() if now - v["time"] > max_age]
    for k in expired:
        del _url_store[k]
    if len(_url_store) > max_entries:
        sorted_keys = sorted(_url_store, key=lambda k: _url_store[k]["time"])
        for k in sorted_keys[: len(_url_store) - max_entries]:
            del _url_store[k]


# ═══════════════════════════════════════════════════════════════
# Stats (stored in /tmp — resets on each Render deploy)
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
# URL validation
# ═══════════════════════════════════════════════════════════════
URL_PATTERN = re.compile(r"https?://\S+")


# ═══════════════════════════════════════════════════════════════
# Platform detection
# ═══════════════════════════════════════════════════════════════
def detect_platform(url: str) -> str:
    u = url.lower()
    platforms = [
        ("youtube.com", "youtu.be", "YouTube"),
        ("x.com", "twitter.com", "Twitter/X"),
        ("instagram.com", None, "Instagram"),
        ("tiktok.com", None, "TikTok"),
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


# ═══════════════════════════════════════════════════════════════
# Video download via subprocess
# ═══════════════════════════════════════════════════════════════
# Why subprocess instead of yt_dlp Python API?
#   - asyncio.to_thread() cannot cancel/kill the thread on timeout.
#     The thread keeps running in the background consuming RAM+CPU.
#   - With subprocess + asyncio.wait_for(), we can proc.kill() on
#     timeout and actually free all resources.
# ═══════════════════════════════════════════════════════════════
def _build_cmd(url: str, quality: str) -> list:
    """Build yt-dlp command with the given format."""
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
    if "audio" not in quality:
        cmd.extend(["--merge-output-format", "mp4"])
    cmd.append(url)
    return cmd


async def _run_ytdlp(cmd: list):
    """Run yt-dlp command, return (returncode, stdout, stderr)."""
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
        return proc.returncode, b"", b"TIMEOUT"
    return proc.returncode, stdout, stderr


async def download_video(url: str, quality: str, fallback_fmt: str | None = None):
    """
    Download video using yt-dlp subprocess with REAL timeout.
    If format not available and fallback is provided, retries with fallback.
    Returns (filepath, title, size_mb, error_string).
    """
    _clean_download_dir()

    # Build primary command
    cmd = _build_cmd(url, quality)
    returncode, stdout, stderr = await _run_ytdlp(cmd)
    err_text = stderr.decode("utf-8", errors="replace").strip()

    # If format not available and we have a fallback, retry once
    if (returncode != 0 and fallback_fmt
            and "format not available" in err_text.lower()):
        logger.info(f"Primary format failed, retrying with fallback: {fallback_fmt}")
        _clean_download_dir()
        cmd2 = _build_cmd(url, fallback_fmt)
        returncode, stdout, stderr = await _run_ytdlp(cmd2)
        err_text = stderr.decode("utf-8", errors="replace").strip()

    if err_text == "TIMEOUT":
        return None, None, None, (
            f"انتهت مدة التحميل ({DOWNLOAD_TIMEOUT} ثانية).\n"
            "جرب جودة متوسطة أو صوت فقط."
        )

    if returncode != 0:
        logger.error(f"yt-dlp rc={returncode}: {err_text[:300]}")
        return None, None, None, _categorize_error(err_text)

    # Read info JSON instead of unreliable stdout
    info = _read_info_json()
    filepath = _find_downloaded_file(info)
    if not filepath:
        return None, None, None, "الملف لم يتم حفظه بشكل صحيح"

    title = info.get("title", "بدون عنوان")[:100]
    filesize = info.get("filesize") or info.get("filesize_approx") or 0
    filesize_mb = round(filesize / (1024 * 1024), 1) if filesize else None

    return filepath, title, filesize_mb, None


async def download_video_safe(url: str, quality_name: str):
    """Wrapper with automatic fallback for format errors."""
    if quality_name == "best":
        primary = (
            "best[filesize<50M][ext=mp4]"
            "/best[filesize<50M]"
            "/best[ext=mp4]"
            "/best"
        )
        fallback = "best"
    elif quality_name == "medium":
        primary = (
            "best[height<=480][ext=mp4]"
            "/best[height<=480]"
            "/best[height<=720][ext=mp4]"
            "/best[height<=720]"
        )
        fallback = "best[height<=480]/best"
    else:  # audio
        primary = "bestaudio[ext=m4a]/bestaudio"
        fallback = "bestaudio"
    return await download_video(url, primary, fallback_fmt=fallback)


def _read_info_json() -> dict:
    """Read the .info.json file written by --write-info-json."""
    try:
        for f in DOWNLOAD_DIR.iterdir():
            if f.name.endswith(".info.json"):
                data = json.loads(f.read_text())
                f.unlink(missing_ok=True)  # clean up
                return data
    except Exception as e:
        logger.warning(f"Failed to read info.json: {e}")
    return {}


def _categorize_error(err_text: str) -> str:
    """Translate yt-dlp stderr into user-friendly Arabic messages."""
    err_lower = err_text.lower()

    if "file too large" in err_lower or "max_filesize" in err_lower:
        return f"الفديو أكبر من {MAX_FILE_SIZE_MB} ميجابايت. جرب جودة أقل."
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
    """
    Find the actually downloaded file on disk.
    After post-processing, the filename may differ from the template.
    """
    vid_id = info.get("id", "")
    ext = info.get("ext", "")

    # 1) Search by video ID in filename
    if vid_id:
        for f in DOWNLOAD_DIR.iterdir():
            if vid_id in f.name and f.stat().st_size > 0:
                return str(f)

    # 2) Try exact expected path
    if ext and vid_id:
        candidate = DOWNLOAD_DIR / f"{vid_id}.{ext}"
        if candidate.exists() and candidate.stat().st_size > 0:
            return str(candidate)

    # 3) Fallback: newest non-empty file
    try:
        files = sorted(
            DOWNLOAD_DIR.iterdir(),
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
    """Remove all files from the download directory (including .info.json)."""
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
        f"سلام {user.first_name}! \u26A1\n\n"
        "ارسل لي رابط فيديو من اي منصة وارجعه لك بالجودة اللي تبيها.\n\n"
        "**المنصات المدعومة:**\n"
        "YouTube, Twitter/X, Instagram, TikTok, Facebook, Reddit, والمزيد\n\n"
        "**الحد الأقصى:** 50 ميجابايت\n\n"
        "**الأوامر:**\n"
        "/start — التعليمات\n"
        "/stats — الإحصائيات (مسؤولين فقط)",
        parse_mode=ParseMode.MARKDOWN,
    )


async def ping_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text("البوت شغّال! \u2705")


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
        f"\U0001F4CA **إحصائيات البوت**\n\n"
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
            text += f"{i}. {name} \u2014 {d['downloads']} طلب ({d['success']}\u2705 {d['fail']}\u274C)\n"

    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)


async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    text = (update.message.text or "").strip()

    # Validate: must contain a URL
    url_match = URL_PATTERN.search(text)
    if not url_match:
        await update.message.reply_text(
            "\u26A0\uFE0F الرجاء إرسال رابط فيديو صحيح.\n"
            "مثال: `https://www.youtube.com/watch?v=...`",
            parse_mode=ParseMode.MARKDOWN,
        )
        return

    url = url_match.group(0)
    platform = detect_platform(url)
    key = store_url(url)

    # Build inline keyboard with SHORT callback_data (well under 64 bytes)
    keyboard = [
        [
            InlineKeyboardButton(
                "\U0001F534 أفضل جودة",
                callback_data=f"dl|best|{key}",
            )
        ],
        [
            InlineKeyboardButton(
                "\U0001F7E2 متوسطة 480p",
                callback_data=f"dl|medium|{key}",
            ),
            InlineKeyboardButton(
                "\U0001F7E1 صوت فقط",
                callback_data=f"dl|audio|{key}",
            ),
        ],
    ]

    await update.message.reply_text(
        f"\U0001F3AC **{platform}**\n\nاختر الجودة:\u2B07\uFE0F",
        parse_mode=ParseMode.MARKDOWN,
        reply_markup=InlineKeyboardMarkup(keyboard),
    )


async def handle_callback(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer()

    parts = query.data.split("|", 2)
    if len(parts) != 3 or parts[0] != "dl":
        await query.edit_message_text("\u26A0\uFE0F خطأ في البيانات. حاول مرة أخرى.")
        return

    _, quality, key = parts

    # Guard: prevent double-click while already processing
    msg_text = query.message.text or ""
    if "\u23F3" in msg_text or "جاري التحميل" in msg_text:
        return  # Already being processed, silently ignore

    # Retrieve URL from store
    url = get_url(key)
    if not url:
        await query.edit_message_text(
            "\u26A0\uFE0F انتهت صلاحية الرابط.\n"
            "أعد إرسال الرابط وحاول مرة أخرى."
        )
        return

    # Quality label (format selection is handled inside download_video_safe)
    if quality == "best":
        label = "\U0001F534 أفضل جودة"
    elif quality == "medium":
        label = "\U0001F7E2 جودة متوسطة"
    else:
        label = "\U0001F7E1 صوت فقط"

    # Show loading message (removes inline keyboard, prevents further clicks)
    await query.edit_message_text(
        f"\U0001F3AC {detect_platform(url)} | {label}\n\n"
        f"\u23F3 جاري التحميل...\n"
        f"_قد يستغرق حتى {DOWNLOAD_TIMEOUT} ثانية_",
        parse_mode=ParseMode.MARKDOWN,
    )

    # Download with semaphore (max 1 concurrent download)
    async with _dl_semaphore:
        filepath, title, size_mb, error = await download_video_safe(url, quality)

    # Record stats
    record_usage(
        query.from_user.id,
        query.from_user.username,
        query.from_user.first_name,
        error is None,
    )

    if error:
        await query.edit_message_text(
            f"\u274C **فشل التحميل:**\n{error}",
            parse_mode=ParseMode.MARKDOWN,
        )
        _clean_download_dir()  # Clean any partial downloads
        return

    # Send the file to user
    video_msg = None
    try:
        cap = f"\U0001F3AC {title}"
        if size_mb:
            cap += f"\n\U0001F4BE {size_mb} MB"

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

        # Delete the "downloading" message after successful send
        try:
            await query.message.delete()
        except Exception:
            pass

        # Auto-delete video message after 10 seconds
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
                "\u274C الفيديو أكبر من 50MB.\nجرب جودة متوسطة أو صوت فقط.",
                parse_mode=ParseMode.MARKDOWN,
            )
        else:
            await query.edit_message_text(
                f"\u274C خطأ في الإرسال: {err[:150]}",
                parse_mode=ParseMode.MARKDOWN,
            )
    finally:
        # Always clean up the downloaded file
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass


async def error_handler(update, context):
    logger.error(f"Handler error: {context.error}", exc_info=context.error)


# ═══════════════════════════════════════════════════════════════
# Startup
# ═══════════════════════════════════════════════════════════════
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    # 1) Flask in daemon thread (health check only)
    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)

    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask health check on port {port}", flush=True)

    # 2) Build the bot
    print("[OK] Building bot...", flush=True)
    app = Application.builder().token(BOT_TOKEN).build()
    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("ping", ping_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(CallbackQueryHandler(handle_callback, pattern=r"^dl\|"))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)
    print("[OK] Handlers registered", flush=True)

    # 3) Run bot in main thread (required for signal handling)
    print("[OK] Starting polling...", flush=True)
    app.run_polling(drop_pending_updates=True)
