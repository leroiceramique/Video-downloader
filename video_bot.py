"""
🎬 بوت تحميل الفيديوهات — Video Downloader Bot
أرسل أي رابط فيديو وسيتم تحميله وإرساله لك
يدعم: YouTube, Twitter/X, Instagram, TikTok, Facebook, Reddit وأكثر
"""

import os
import sys
from pathlib import Path

from telegram import Update, BotCommand
from telegram.ext import (
    Application, MessageHandler, CommandHandler,
    filters, ContextTypes
)
import yt_dlp

# ═══════════════════════════════════════════════════════════
# إعدادات
# ═══════════════════════════════════════════════════════════
BOT_TOKEN = os.environ.get("BOT_TOKEN", "")
MAX_FILE_SIZE = 45 * 1024 * 1024  # 45MB (Telegram limit ~50MB)

# ═══════════════════════════════════════════════════════════
# yt-dlp إعدادات
# ═══════════════════════════════════════════════════════════
YDL_VIDEO_OPTS = {
    'format': f'best[filesize<{MAX_FILE_SIZE}]/bestvideo[filesize<{MAX_FILE_SIZE}]+bestaudio/best',
    'outtmpl': '/tmp/video_%(id)s.%(ext)s',
    'quiet': True,
    'no_warnings': True,
    'max_filesize': MAX_FILE_SIZE,
    'merge_output_format': 'mp4',
    'postprocessors': [{'key': 'FFmpegMerge', 'preferedformat': 'mp4'}],
}

YDL_AUDIO_OPTS = {
    'format': 'bestaudio/best',
    'outtmpl': '/tmp/audio_%(id)s.%(ext)s',
    'quiet': True,
    'no_warnings': True,
    'postprocessors': [{
        'key': 'FFmpegExtractAudio',
        'preferredcodec': 'mp3',
        'preferredquality': '192',
    }],
}

YDL_SHORT_OPTS = {
    'format': 'worst[height>=240]/worst',
    'outtmpl': '/tmp/short_%(id)s.%(ext)s',
    'quiet': True,
    'no_warnings': True,
    'max_filesize': MAX_FILE_SIZE,
    'merge_output_format': 'mp4',
}


# ═══════════════════════════════════════════════════════════
# أوامر البوت
# ═══════════════════════════════════════════════════════════
async def start_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
    text = ("🎬 **بوت تحميل الفيديوهات**\n\n"
            "أرسل رابط فيديو وسيتم تحميله لك\n\n"
            "**المنصات المدعومة:**\n"
            "• YouTube\n"
            "• Twitter / X\n"
            "• Instagram\n"
            "• TikTok\n"
            "• Facebook\n"
            "• Reddit\n"
            "• وأكثر...\n\n"
            "**الأوامر:**\n"
            "• `/start` — التعليمات\n"
            "• `/audio رابط` — تحميل صوت فقط 🎵\n"
            "• `/quality` — تغيير الجودة")
    await update.message.reply_text(text, parse_mode='Markdown')


async def audio_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
    url = update.message.text.replace('/audio', '').strip()
    if not url:
        await update.message.reply_text(
            '❌ أرسل الرابط هكذا:\n`/audio https://...`',
            parse_mode='Markdown'
        )
        return
    await process_url(update, ctx, url, mode='audio')


async def quality_cmd(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
    if not ctx.user_data.get('quality'):
        ctx.user_data['quality'] = 'high'
    current = ctx.user_data['quality']
    qmap = {'high': 'medium', 'medium': 'low', 'low': 'high'}
    qar = {'high': 'عالية 🔵', 'medium': 'متوسطة 🟡', 'low': 'منخفضة 🟢'}
    ctx.user_data['quality'] = qmap[current]
    new_q = qmap[current]
    await update.message.reply_text(f'✅ الجودة: **{qar[new_q]}**', parse_mode='Markdown')


# ═══════════════════════════════════════════════════════════
# فحص الروابط
# ═══════════════════════════════════════════════════════════
def is_url(text: str) -> bool:
    return any(text.startswith(p) for p in ['http://', 'https://', 't.me/'])


# ═══════════════════════════════════════════════════════════
# تحميل وإرسال
# ═══════════════════════════════════════════════════════════
async def process_url(update: Update, ctx: ContextTypes.DEFAULT_TYPE,
                     url: str, mode: str = 'video'):
    processing = await update.message.reply_text('⏳ جاري التحميل... انتظر')

    try:
        quality = (ctx.user_data or {}).get('quality', 'high')

        if mode == 'audio':
            opts = YDL_AUDIO_OPTS.copy()
        elif quality == 'low':
            opts = YDL_SHORT_OPTS.copy()
        else:
            opts = YDL_VIDEO_OPTS.copy()
            if quality == 'medium':
                opts['format'] = 'best[filesize<20M]/bestvideo[filesize<20M]+bestaudio/best'

        with yt_dlp.YoutubeDL(opts) as ydl:
            info = ydl.extract_info(url, download=True)
            if not info:
                raise Exception('لم يتم العثور على فيديو')

            filename = ydl.prepare_filename(info)

            # بحث عن الملف بعد التحويل
            if not os.path.exists(filename):
                vid_id = info.get('id', '')
                for ext in ['mp4', 'mp3', 'webm', 'mkv']:
                    for prefix in ['video_', 'audio_', 'short_']:
                        candidate = f'/tmp/{prefix}{vid_id}.{ext}'
                        if os.path.exists(candidate):
                            filename = candidate
                            break
                    if os.path.exists(filename):
                        break

            if not os.path.exists(filename):
                # بحث أوسع
                possible = list(Path('/tmp').glob(f'*{info.get("id", "")}*'))
                if possible:
                    filename = str(possible[-1])
                else:
                    raise Exception('فشل حفظ الملف')

            # معلومات
            title = info.get('title', 'بدون عنوان')[:100]
            duration = info.get('duration', 0)
            if duration:
                mins, secs = divmod(int(duration), 60)
                hours, mins = divmod(mins, 60)
                dur_str = f'{hours}:{mins:02d}:{secs:02d}' if hours else f'{mins}:{secs:02d}'
            else:
                dur_str = ''

            await processing.delete()

            # إرسال
            caption = f'🎵 {title}' if mode == 'audio' else f'🎬 {title}'
            if dur_str:
                caption += f'  |  ⏱ {dur_str}'

            with open(filename, 'rb') as f:
                if mode == 'audio':
                    await update.message.reply_audio(f, caption=caption[:1024])
                else:
                    await update.message.reply_video(f, caption=caption[:1024],
                                                       supports_streaming=True)

        # حذف الملف
        try:
            os.remove(filename)
        except Exception:
            pass

    except yt_dlp.utils.FileTooBigError:
        await processing.edit_text(
            '❌ الفيديو كبير (>50MB)\n📥 جرّب `/quality` وخليها متوسطة'
        )
    except yt_dlp.utils.UnsupportedError:
        await processing.edit_text('❌ هذه المنصة غير مدعومة')
    except Exception as e:
        err = str(e)[:200]
        try:
            await processing.edit_text(f'❌ خطأ: {err}')
        except Exception:
            pass


async def handle_message(update: Update, ctx: ContextTypes.DEFAULT_TYPE):
    text = update.message.text or ''
    if is_url(text):
        await process_url(update, ctx, text, mode='video')


# ═══════════════════════════════════════════════════════════
# تشغيل البوت
# ═══════════════════════════════════════════════════════════
def main():
    if not BOT_TOKEN:
        print('❌ BOT_TOKEN غير موجود!')
        sys.exit(1)

    print('🚀 تشغيل بوت تحميل الفيديوهات...')
    app = Application.builder().token(BOT_TOKEN).build()

    app.add_handler(CommandHandler('start', start_cmd))
    app.add_handler(CommandHandler('audio', audio_cmd))
    app.add_handler(CommandHandler('quality', quality_cmd))
    app.add_handler(MessageHandler(filters.TEXT & ~filters.COMMAND, handle_message))

    async def post_init(app):
        commands = [
            BotCommand('start', 'التعليمات'),
            BotCommand('audio', 'تحميل صوت فقط'),
            BotCommand('quality', 'تغيير الجودة'),
        ]
        await app.bot.set_my_commands(commands)
        print('✅ البوت جاهز')

    app.post_init = post_init
    app.run_polling(drop_pending_updates=True)


if __name__ == '__main__':
    main()
