# ═══════════════════════════════════════════════════════════════
# خدمة واحدة موحّدة — تطبيق الويب SnagLoad (Next.js) + بوت تيليجرام
# Node 20 + Python 3 + yt-dlp + ffmpeg في حاوية واحدة
# ═══════════════════════════════════════════════════════════════
FROM node:20-bookworm-slim

# أدوات النظام: بايثون للبوت + ffmpeg للتحويلات + yt-dlp لكلا الجزأين
RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-pip ffmpeg ca-certificates \
    && pip3 install --break-system-packages --no-cache-dir \
      yt-dlp \
      "python-telegram-bot[job-queue]==21.4" \
      "flask==3.0.3" \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# 1) اعتمادات الويب أولاً (طبقة مخبأة تُسرّع إعادة البناء)
COPY webapp/package.json webapp/package-lock.json* ./webapp/
RUN cd webapp && (npm ci --no-audit --no-fund || npm install --no-audit --no-fund)

# 2) بقية ملفات الويب ثم البناء (قبل ضبط حد الذاكرة — البناء يحتاج ذاكرة كاملة)
COPY webapp/ ./webapp/
ENV NEXT_TELEMETRY_DISABLED=1
RUN cd webapp && npm run build

# 3) ملفات البوت
COPY bot.py ./bot.py

# 4) ملف الإقلاع المشترك
COPY start.sh /start.sh
RUN chmod +x /start.sh

# خفض استهلاك ذاكرة Node وقت التشغيل فقط (مهم على خطة 512MB)
ENV NODE_OPTIONS=--max-old-space-size=384

EXPOSE 3000
CMD ["/start.sh"]
