import os
import re
import json
import logging
import asyncio
import time
import urllib.request
from pathlib import Path
from threading import Thread

from flask import Flask
from telegram import Update, InlineKeyboardButton, InlineKeyboardMarkup
from telegram.ext import (
    Application, CommandHandler, MessageHandler,
    CallbackQueryHandler, filters, ContextTypes,
)
from telegram.constants import ParseMode

BOT_TOKEN = os.environ["BOT_TOKEN"]
ADMIN_IDS = json.loads(os.environ.get("ADMIN_IDS", "[]"))
STATS_FILE = Path("/tmp/bot_stats.json")
DOWNLOAD_DIR = Path("/tmp/downloads")
DOWNLOAD_DIR.mkdir(exist_ok=True)
MAX_FILE_SIZE_MB = 50
DOWNLOAD_TIMEOUT = 90

for f in DOWNLOAD_DIR.iterdir():
    try:
        f.unlink()
    except Exception:
        pass

logging.basicConfig(format="%(asctime)s [%(levelname)s] %(message)s", level=logging.INFO)
logger = logging.getLogger(__name__)

flask_app = Flask("")
@flask_app.route("/")
def health():
    return "OK", 200

_dl_semaphore = asyncio.Semaphore(1)

_url_store = {}
_url_counter = 0

def store_url(url):
    global _url_counter
    _url_counter += 1
    key = f"{_url_counter:x}"
    _url_store[key] = {"url": url, "time": time.time()}
    _cleanup_url_store()
    return key

def get_url(key):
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
        for k in sorted_keys[:len(_url_store) - max_entries]:
            del _url_store[k]

def load_stats():
    if STATS_FILE.exists():
        try:
            return json.loads(STATS_FILE.read_text())
        except (json.JSONDecodeError, IOError):
            pass
    return {"total_downloads": 0, "users": {}, "started_at": time.strftime("%Y-%m-%dT%H:%M:%SZ")}

def save_stats(stats):
    try:
        STATS_FILE.write_text(json.dumps(stats, ensure_ascii=False, indent=2))
    except Exception:
        pass

def record_usage(user_id, username, first_name, success):
    stats = load_stats()
    uid = str(user_id)
    if uid not in stats["users"]:
        stats["users"][uid] = {"username": username or "", "first_name": first_name or "", "first_seen": time.strftime("%Y-%m-%dT%H:%M:%SZ"), "downloads": 0, "success": 0, "fail": 0}
    stats["users"][uid]["downloads"] += 1
    if success:
        stats["users"][uid]["success"] += 1
    else:
        stats["users"][uid]["fail"] += 1
    stats["total_downloads"] += 1
    save_stats(stats)

URL_PATTERN = re.compile(r"https?://\S+")

def detect_platform(url):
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

async def download_video(url, quality):
    output_template = str(DOWNLOAD_DIR / "%(id)s.%(ext)s")
    cmd = [
        "yt-dlp", "-f", quality,
        "--max-filesize", str(MAX_FILE_SIZE_MB * 1024 * 1024),
        "-o", output_template, "--no-playlist",
        "--no-warnings", "--quiet",
        "--socket-timeout", "30", "--retries", "2",
        "--http-chunk-size", "10485760",
        "--write-info-json",
    ]
    if "audio" not in quality:
        cmd.extend(["--merge-output-format", "mp4"])
    cmd.append(url)

    proc = None
    try:
        proc = await asyncio.create_subprocess_exec(
            *cmd, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE,
        )
        try:
            stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=DOWNLOAD_TIMEOUT)
        except asyncio.TimeoutError:
            logger.warning(f"Timeout {DOWNLOAD_TIMEOUT}s for: {url[:80]}")
            try:
                proc.kill()
            except ProcessLookupError:
                pass
            try:
                await asyncio.wait_for(proc.wait(), timeout=5)
            except asyncio.TimeoutError:
                pass
            return None, None, None, f"انتهت مدة التحميل ({DOWNLOAD_TIMEOUT} ثانية).\nجرب جودة متوسطة أو صوت فقط."

        if proc.returncode != 0:
            err_text = stderr.decode("utf-8", errors="replace").strip()
            logger.error(f"yt-dlp rc={proc.returncode}: {err_text[:300]}")
            return None, None, None, _categorize_error(err_text)

        info_file = None
        video_file = None
        for f in DOWNLOAD_DIR.iterdir():
            if f.name.endswith(".info.json"):
                info_file = f
            elif f.stat().st_size > 0:
                video_file = f

        title = "بدون عنوان"
        filesize_mb = None
        if info_file:
            try:
                info = json.loads(info_file.read_text())
                title = info.get("title", title)[:100]
                filesize = info.get("filesize") or info.get("filesize_approx") or 0
                filesize_mb = round(filesize / (1024 * 1024), 1) if filesize else None
            except Exception:
                pass
            try:
                info_file.unlink()
            except Exception:
                pass

        if not video_file:
            return None, None, None, "الملف لم يتم تحميله"

        return str(video_file), title, filesize_mb, None

    except Exception as e:
        logger.error(f"Download error: {e}", exc_info=True)
        return None, None, None, f"خطأ غير متوقع: {str(e)[:120]}"

def _categorize_error(err_text):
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

def _clean_download_dir():
    for f in DOWNLOAD_DIR.iterdir():
        try:
            f.unlink()
        except Exception:
            pass

async def _self_ping():
    public_url = os.environ.get("RENDER_EXTERNAL_URL", "")
    if not public_url:
        logger.warning("No RENDER_EXTERNAL_URL, self-ping disabled")
        return
    while True:
        await asyncio.sleep(300)
        try:
            urllib.request.urlopen(public_url, timeout=10)
            logger.info("Self-ping OK")
        except Exception as e:
            logger.warning(f"Self-ping failed: {e}")

async def start_cmd(update, context):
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

async def ping_cmd(update, context):
    await update.message.reply_text("البوت شغّال! \u2705")

async def stats_cmd(update, context):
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
    text = (f"\U0001F4CA **إحصائيات البوت**\n\n"
            f"تاريخ التشغيل: `{started}`\n"
            f"إجمالي الطلبات: **{total}**\n"
            f"ناجحة: **{success}** | فاشلة: **{fail}**\n"
            f"المستخدمون الفريدون: **{unique}**\n\n")
    top = sorted(stats["users"].items(), key=lambda x: x[1]["downloads"], reverse=True)[:10]
    if top:
        text += "**الأكثر نشاطاً:**\n"
        for i, (uid, d) in enumerate(top, 1):
            name = d.get("first_name") or d.get("username") or uid
            text += f"{i}. {name} \u2014 {d['downloads']} طلب ({d['success']}\u2705 {d['fail']}\u274C)\n"
    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)

async def handle_message(update, context):
    text = (update.message.text or "").strip()
    url_match = URL_PATTERN.search(text)
    if not url_match:
        await update.message.reply_text(
            "\u26A0\uFE0F الرجاء إرسال رابط فيديو صحيح.\nمثال: `https://www.youtube.com/watch?v=...`",
            parse_mode=ParseMode.MARKDOWN,
        )
        return
    url = url_match.group(0)
    platform = detect_platform(url)
    key = store_url(url)
    keyboard = [
        [InlineKeyboardButton("\U0001F534 أفضل جودة", callback_data=f"dl|best|{key}")],
        [
            InlineKeyboardButton("\U0001F7E2 متوسطة 480p", callback_data=f"dl|medium|{key}"),
            InlineKeyboardButton("\U0001F7E1 صوت فقط", callback_data=f"dl|audio|{key}"),
        ],
    ]
    await update.message.reply_text(
        f"\U0001F3AC **{platform}**\n\nاختر الجودة:\u2B07\uFE0F",
        parse_mode=ParseMode.MARKDOWN,
        reply_markup=InlineKeyboardMarkup(keyboard),
    )

async def handle_callback(update, context):
    query = update.callback_query
    await query.answer()
    parts = query.data.split("|", 2)
    if len(parts) != 3 or parts[0] != "dl":
        await query.edit_message_text("\u26A0\uFE0F خطأ في البيانات. حاول مرة أخرى.")
        return
    _, quality, key = parts
    msg_text = query.message.text or ""
    if "\u23F3" in msg_text or "جاري التحميل" in msg_text:
        return
    url = get_url(key)
    if not url:
        await query.edit_message_text("\u26A0\uFE0F انتهت صلاحية الرابط.\nأعد إرسال الرابط وحاول مرة أخرى.")
        return
    if quality == "best":
        fmt = "best[filesize<50M][ext=mp4]/best[filesize<50M]/best[ext=mp4]/best"
        label = "\U0001F534 أفضل جودة"
    elif quality == "medium":
        fmt = "best[height<=480][ext=mp4]/best[height<=480]"
        label = "\U0001F7E2 جودة متوسطة"
    else:
        fmt = "bestaudio[ext=m4a]/bestaudio"
        label = "\U0001F7E1 صوت فقط"
    await query.edit_message_text(
        f"\U0001F3AC {detect_platform(url)} | {label}\n\n\u23F3 جاري التحميل...\n_قد يستغرق حتى {DOWNLOAD_TIMEOUT} ثانية_",
        parse_mode=ParseMode.MARKDOWN,
    )
    async with _dl_semaphore:
        filepath, title, size_mb, error = await download_video(url, fmt)
    record_usage(query.from_user.id, query.from_user.username, query.from_user.first_name, error is None)
    if error:
        await query.edit_message_text(f"\u274C **فشل التحميل:**\n{error}", parse_mode=ParseMode.MARKDOWN)
        _clean_download_dir()
        return
    try:
        cap = f"\U0001F3AC {title}"
        if size_mb:
            cap += f"\n\U0001F4BE {size_mb} MB"
        with open(filepath, "rb") as f:
            if quality == "audio":
                msg = await context.bot.send_audio(chat_id=query.message.chat_id, audio=f, title=title[:200], caption=cap[:1024])
            else:
                msg = await context.bot.send_video(chat_id=query.message.chat_id, video=f, caption=cap[:1024], supports_streaming=True)
        try:
            await query.message.delete()
        except Exception:
            pass
        await asyncio.sleep(10)
        try:
            await msg.delete()
        except Exception:
            pass
    except Exception as e:
        err = str(e)
        logger.error(f"Send error: {err}")
        if "too large" in err.lower() or "file is too big" in err.lower():
            await query.edit_message_text("\u274C الفيديو أكبر من 50MB.\nجرب جودة متوسطة أو صوت فقط.", parse_mode=ParseMode.MARKDOWN)
        else:
            await query.edit_message_text(f"\u274C خطأ في الإرسال: {err[:150]}", parse_mode=ParseMode.MARKDOWN)
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass

async def error_handler(update, context):
    logger.error(f"Handler error: {context.error}", exc_info=context.error)

if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))
    def _run_flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)
    Thread(target=_run_flask, daemon=True).start()
    print(f"[OK] Flask on port {port}", flush=True)
    print("[OK] Building bot...", flush=True)
    app = Application.builder().token(BOT_TOKEN).build()
    async def post_init(application):
        asyncio.create_task(_self_ping())
        print("[OK] Self-ping started", flush=True)
    app.post_init = post_init
    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("ping", ping_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(CallbackQueryHandler(handle_callback, pattern=r"^dl\|"))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)
    print("[OK] Starting polling...", flush=True)
    app.run_polling(drop_pending_updates=True)
