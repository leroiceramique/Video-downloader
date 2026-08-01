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

# ─── Flask (keep-alive for Render) ───
flask_app = Flask("")

@flask_app.route("/")
def health():
    return "OK", 200

# ─── Stats Management ───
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
async def download_video(url: str, quality: str = "best") -> tuple[str | None, str | None, float | None, str | None]:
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
        return None, None, None, f"الفديو أكبر من {MAX_FILE_SIZE_MB} ميجابايت (الحد الأقصى لتيليجرام)"
    except yt_dlp.utils.UnsupportedError:
        return None, None, None, "هذه المنصة غير مدعومة بعد"
    except yt_dlp.utils.ExtractorError as e:
        return None, None, None, f"خطأ في استخراج الفيديو: {str(e)[:200]}"
    except Exception as e:
        logger.error(f"Download error: {e}")
        return None, None, None, f"خطأ غير متوقع: {str(e)[:200]}"


# ─── Platform Detection ───
def detect_platform(url: str) -> str:
    url_lower = url.lower()
    if "youtube.com" in url_lower or "youtu.be" in url_lower:
        return "YouTube"
    elif "x.com" in url_lower or "twitter.com" in url_lower:
        return "Twitter/X"
    elif "instagram.com" in url_lower:
        return "Instagram"
    elif "tiktok.com" in url_lower:
        return "TikTok"
    elif "facebook.com" in url_lower or "fb.watch" in url_lower:
        return "Facebook"
    elif "dailymotion.com" in url_lower:
        return "Dailymotion"
    elif "vimeo.com" in url_lower:
        return "Vimeo"
    elif "reddit.com" in url_lower:
        return "Reddit"
    return "أخرى"


# ─── Handlers ───
async def start_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    text = (
        f"سلام {user.first_name}! \u26A1\n\n"
        "ارسل لي رابط فيديو من اي منصة وارجع لك ملف الفيديو للتحميل.\n\n"
        "**المنصات المدعومة:**\n"
        "\u2022 YouTube\n"
        "\u2022 Twitter / X\n"
        "\u2022 Instagram\n"
        "\u2022 TikTok\n"
        "\u2022 Facebook\n"
        "\u2022 Dailymotion\n"
        "\u2022 Vimeo\n"
        "\u2022 Reddit\n"
        "\u2022 والمزيد...\n\n"
        "**الحد الأقصى:** 50 ميجابايت\n"
        "**ملاحظة:** اضغط على زر الجودة بعد إرسال الرابط"
    )
    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)


async def stats_cmd(update: Update, context: ContextTypes.DEFAULT_TYPE):
    user = update.effective_user
    if ADMIN_IDS and user.id not in ADMIN_IDS:
        await update.message.reply_text("هذا الأمر للمسؤولين فقط.")
        return

    stats = load_stats()
    total = stats["total_downloads"]
    unique_users = len(stats["users"])
    started = stats.get("started_at", "غير معروف")

    top_users = sorted(
        stats["users"].items(),
        key=lambda x: x[1]["downloads"],
        reverse=True,
    )[:10]

    text = (
        f"\U0001F4CA **إحصائيات البوت**\n\n"
        f"\U0001F4C5 تاريخ التشغيل: `{started[:10]}`\n"
        f"\U0001F504 إجمالي الطلبات: **{total}**\n"
        f"\U0001F465 المستخدمون الفريدون: **{unique_users}**\n\n"
    )

    if top_users:
        text += "**\U0001F3C6 أكثر المستخدمين نشاطاً:**\n"
        for i, (uid, data) in enumerate(top_users, 1):
            name = data.get("first_name") or data.get("username") or uid
            username_display = f"@{data['username']}" if data.get("username") else ""
            text += (
                f"{i}. {name} {username_display}\n"
                f"   \u2502 {data['downloads']} طلب ({data['success']} نجح, {data['fail']} فشل)\n"
            )

    await update.message.reply_text(text, parse_mode=ParseMode.MARKDOWN)


async def handle_message(update: Update, context: ContextTypes.DEFAULT_TYPE):
    url = update.message.text.strip()
    platform = detect_platform(url)

    keyboard = [
        [
            InlineKeyboardButton(
                "\U0001F534 أفضل جودة (MP4)",
                callback_data=f"dl|best|{url[:200]}",
            ),
        ],
        [
            InlineKeyboardButton(
                "\U0001F7E2 جودة متوسطة (480p)",
                callback_data=f"dl|medium|{url[:200]}",
            ),
            InlineKeyboardButton(
                "\U0001F7E1 صوت فقط",
                callback_data=f"dl|audio|{url[:200]}",
            ),
        ],
    ]
    reply_markup = InlineKeyboardMarkup(keyboard)

    await update.message.reply_text(
        f"\U0001F3AC المنصة: **{platform}**\n\n"
        f"اختر الجودة المطلوبة \u2B07\uFE0F",
        parse_mode=ParseMode.MARKDOWN,
        reply_markup=reply_markup,
    )


async def handle_quality_callback(update: Update, context: ContextTypes.DEFAULT_TYPE):
    query = update.callback_query
    await query.answer()

    user = query.from_user
    data_parts = query.data.split("|", 2)

    if len(data_parts) != 3:
        await query.edit_message_text("خطأ في البيانات.")
        return

    quality_type, quality, url = data_parts

    if quality == "best":
        format_str = "best[filesize<50M][ext=mp4]/best[filesize<50M]/best[ext=mp4]/best"
        quality_label = "\U0001F534 أفضل جودة"
    elif quality == "medium":
        format_str = "best[height<=480][ext=mp4]/best[height<=480]"
        quality_label = "\U0001F7E2 جودة متوسطة"
    else:
        format_str = "bestaudio[ext=m4a]/bestaudio"
        quality_label = "\U0001F7E1 صوت فقط"

    platform = detect_platform(url)

    await query.edit_message_text(
        f"\U0001F3AC المنصة: **{platform}**\n"
        f"\U0001F3A5 الجودة: {quality_label}\n\n"
        f"\u23F3 جاري التحميل... قد يستغرق بضع ثوانٍ",
        parse_mode=ParseMode.MARKDOWN,
    )

    filepath, title, filesize_mb, error = await download_video(url, format_str)

    success = error is None
    record_usage(user.id, user.username, user.first_name, success)

    if error:
        await query.edit_message_text(
            f"\u274C **فشل التحميل**\n\n"
            f"**السبب:** {error}\n\n"
            f"جرب مرة أخرى أو أرسل رابطاً آخر.",
            parse_mode=ParseMode.MARKDOWN,
        )
        return

    try:
        caption = f"\U0001F3AC {title}"
        if filesize_mb:
            caption += f"\n\U0001F4BE {filesize_mb} MB"

        with open(filepath, "rb") as f:
            if quality_type == "audio":
                await context.bot.send_audio(
                    chat_id=query.message.chat_id,
                    audio=f,
                    title=title,
                    caption=caption,
                )
            else:
                await context.bot.send_video(
                    chat_id=query.message.chat_id,
                    video=f,
                    caption=caption,
                    supports_streaming=True,
                )

        await query.message.delete()

    except Exception as e:
        err_str = str(e)
        if "too large" in err_str.lower() or "too big" in err_str.lower():
            await query.edit_message_text(
                f"\u274C الفيديو أكبر من الحد المسموح (50 MB)\n\n"
                f"جرب اختيار **جودة متوسطة** أو **صوت فقط**.",
                parse_mode=ParseMode.MARKDOWN,
            )
        else:
            await query.edit_message_text(
                f"\u274C خطأ في الإرسال: {err_str[:200]}",
                parse_mode=ParseMode.MARKDOWN,
            )
    finally:
        try:
            if filepath and Path(filepath).exists():
                Path(filepath).unlink()
        except Exception:
            pass


async def error_handler(update: object, context: ContextTypes.DEFAULT_TYPE):
    logger.error(f"Bot error: {context.error}", exc_info=context.error)


# ─── Telegram Bot (runs in a thread) ───
def run_bot():
    app = Application.builder().token(BOT_TOKEN).build()

    app.add_handler(CommandHandler("start", start_cmd))
    app.add_handler(CommandHandler("stats", stats_cmd))
    app.add_handler(CallbackQueryHandler(handle_quality_callback, pattern=r"^dl\|"))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))
    app.add_error_handler(error_handler)

    logger.info("Telegram bot starting with polling...")
    app.run_polling(drop_pending_updates=True)


# ─── Main ───
if __name__ == "__main__":
    port = int(os.environ.get("PORT", 10000))

    # Start Telegram bot in background thread
    bot_thread = Thread(target=run_bot, daemon=True)
    bot_thread.start()
    logger.info("Bot thread started")

    # Run Flask on main thread (Render needs this to detect the port)
    logger.info(f"Flask starting on port {port}...")
    flask_app.run(host="0.0.0.0", port=port)
