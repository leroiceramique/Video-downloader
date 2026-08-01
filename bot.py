import os
import re
import json
import logging
import asyncio
from pathlib import Path
from datetime import datetime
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

# ─── Logging ───
logging.basicConfig(
    format="%(asctime)s [%(levelname)s] %(message)s",
    level=logging.INFO,
)
logger = logging.getLogger(__name__)

# ─── Config ───
BOT_TOKEN = os.environ["BOT_TOKEN"]
ADMIN_IDS = json.loads(os.environ.get("ADMIN_IDS", "[]"))
STATS_FILE = Path("/tmp/bot_stats.json")
DOWNLOAD_DIR = Path("/tmp/downloads")
DOWNLOAD_DIR.mkdir(exist_ok=True)
MAX_FILE_SIZE_MB = 50

# ─── Flask (health check for Render) ───
flask_app = Flask("")

@flask_app.route("/")
def health():
    return "OK", 200


# ─── Stats ───
def load_stats() -> dict:
    if STATS_FILE.exists():
        try:
            return json.loads(STATS_FILE.read_text())
        except (json.JSONDecodeError, IOError):
            pass
    return {"total_downloads": 0, "users": {}, "started_at": datetime.utcnow().isoformat()}


def save_stats(stats: dict):
    STATS_FILE.write_text(json.dumps(stats, ensure_ascii=False, indent=2))


def record_usage(user_id: int, username: str, first_name: str, success: bool):
    stats = load_stats()
    uid = str(user_id)
    if uid not in stats["users"]:
        stats["users"][uid] = {
            "username": username or "",
            "first_name": first_name or "",
            "first_seen": datetime.utcnow().isoformat(),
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


# ─── Video Downloader ───
async def download_video(url, quality="best"):
    import yt_dlp

    ydl_opts = {
        "format": quality,
        "outtmpl": str(DOWNLOAD_DIR / "%(title).50s_%(id)s.%(ext)s"),
        "max_filesize": MAX_FILE_SIZE_MB * 1024 * 1024,
        "no_warnings": True,
        "quiet": True,
        "socket_timeout": 30,
        "retries": 3,
        "noplaylist": True,
    }

    try:
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            info = await asyncio.to_thread(ydl.extract_info, url, download=True)
            if info is None:
                return None, None, None, "فشل في استخراج معلومات الفيديو"

            filepath = ydl.prepare_filename(info)
            title = info.get("title", "بدون عنوان")[:100]
            filesize = info.get("filesize") or info.get("filesize_approx") or 0
            filesize_mb = round(filesize / (1024 * 1024), 1) if filesize else None

            if not Path(filepath).exists():
                return None, None, None, "الملف لم يتم تحميله"

            return filepath, title, filesize_mb, None

    except yt_dlp.utils.MaxDownloadSizeError:
        return None, None, None, "الفديو أكبر من 50 ميجابايت"
    except yt_dlp.utils.UnsupportedError:
        return None, None, None, "هذه المنصة غير مدعومة"
    except yt_dlp.utils.ExtractorError as e:
        return None, None, None, f"خطأ في الاستخراج: {str(e)[:150]}"
    except Exception as e:
        logger.error(f"Download error: {e}")
        return None, None, None, f"خطأ: {str(e)[:150]}"


# ─── Platform Detection ───
def detect_platform(url):
    u = url.lower()
    if "youtube.com" in u or "youtu.be" in u: return "YouTube"
    if "x.com" in u or "twitter.com" in u: return "Twitter/X"
    if "instagram.com" in u: return "Instagram"
    if "tiktok.com" in u: return "TikTok"
    if "facebook.com" in u or "fb.watch" in u: return "Facebook"
    if "dailymotion.com" in u: return "Dailymotion"
    if "vimeo.com" in u: return "Vimeo"
    if "reddit.com" in u: return "Reddit"
    return "أخرى"


# ─── Handlers ───
async def ping_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    await update.message.reply_text("البوت شغّال! ✅")


async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    await update.message.reply_text(
        f"سلام {user.first_name}! ⚡\n\n"
        "ارسل لي رابط فيديو من اي منصة وارجع لك ملف الفيديو.\n\n"
        "**المنصات:** YouTube, Twitter/X, Instagram, TikTok, Facebook, والمزيد\n\n"
        "**الحد الأقصى:** 50 ميجابايت",
        parse_mode=ParseMode.MARKDOWN,
    )


async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("هذا الأمر للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats["total_downloads"]
    unique = len(stats["users"])
    started = stats.get("started_at", "?")[:10]

    text = (
        f"📊 **إحصائيات**\n\n"
        f"التشغيل: `{started}`\n"
        f"الطلبات: **{total}**\n"
        f"المستخدمون: **{unique}**\n\n"
    )

    top = sorted(stats["users"].items(), key=lambda x: x[1]["downloads"], reverse=True)[:10]
    if top:
        text += "**الأكثر نشاطاً:**\n"
        for i, (uid, d) in enumerate(top, 1):
            name = d.get("first_name") or d.get("username") or uid
            text += f"{i}. {name} - {d['downloads']} طلب\n"

    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)


async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    url = update.message.text.strip()
    platform = detect_platform(url)

    keyboard = [
        [InlineKeyboardButton("🔴 أفضل جودة", callback_data=f"dl|best|{url[:200]}")],
        [
            InlineKeyboardButton("🟢 متوسطة 480p", callback_data=f"dl|medium|{url[:200]}"),
            InlineKeyboardButton("🟡 صوت فقط", callback_data=f"dl|audio|{url[:200]}"),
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
    if len(parts) != 3:
        await query.edit_message_text("خطأ.")
        return

    qtype, quality, url = parts

    if quality == "best":
        fmt = "best[filesize<50M][ext=mp4]/best[filesize<50M]/best[ext=mp4]/best"
        label = "🔴 أفضل جودة"
    elif quality == "medium":
        fmt = "best[height<=480][ext=mp4]/best[height<=480]"
        label = "🟢 جودة متوسطة"
    else:
        fmt = "bestaudio[ext=m4a]/bestaudio"
        label = "🟡 صوت فقط"

    await query.edit_message_text(
        f"🎬 {detect_platform(url)} | {label}\n\n⏳ جاري التحميل...",
        parse_mode=ParseMode.MARKDOWN,
    )

    filepath, title, size_mb, error = await download_video(url, fmt)
    record_usage(query.from_user.id, query.from_user.username, query.from_user.first_name, error is None)

    if error:
        await query.edit_message_text(f"❌ **فشل:** {error}", parse_mode=ParseMode.MARKDOWN)
        return

    try:
        cap = f"🎬 {title}"
        if size_mb:
            cap += f"\n💾 {size_mb} MB"

        with open(filepath, "rb") as f:
            if qtype == "audio":
                await context.bot.send_audio(chat_id=query.message.chat_id, audio=f, title=title, caption=cap)
            else:
                await context.bot.send_video(chat_id=query.message.chat_id, video=f, caption=cap, supports_streaming=True)
        await query.message.delete()
    except Exception as e:
        err = str(e)
        if "too large" in err.lower() or "too big" in err.lower():
            await query.edit_message_text("❌ الفيديو أكبر من 50MB. جرب جودة متوسطة أو صوت فقط.", parse_mode=ParseMode.MARKDOWN)
        else:
            await query.edit_message_text(f"❌ {err[:150]}", parse_mode=ParseMode.MARKDOWN)
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass


async def error_handler(update, context):
    logger.error(f"Error: {context.error}", exc_info=context.error)


# ─── STARTUP ───
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    # 1) Flask in daemon thread
    def _flask():
        flask_app.run(host="0.0.0.0", port=port, use_reloader=False)
    Thread(target=_flask, daemon=True).start()
    print(f"[OK] Flask on port {port}", flush=True)

    # 2) Build bot
    print("[OK] Building bot...", flush=True)
    application = Application.builder().token(BOT_TOKEN).build()
    application.add_handler(CommandHandler("start", start_cmd))
    application.add_handler(CommandHandler("ping", ping_cmd))
    application.add_handler(CommandHandler("stats", stats_cmd))
    application.add_handler(CallbackQueryHandler(handle_callback, pattern=r"^dl\|"))
    application.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    application.add_error_handler(error_handler)
    print("[OK] Handlers registered", flush=True)

    # 3) Run bot in main thread
    print("[OK] Starting polling...", flush=True)
    application.run_polling(drop_pending_updates=True)
