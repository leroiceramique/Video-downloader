# صورة تطبيق الويب — تشمل Node + yt-dlp + ffmpeg في بيئة واحدة
FROM node:20-bookworm-slim

# تثبيت أدوات التحميل
RUN apt-get update && apt-get install -y --no-install-recommends \
      python3 python3-pip ffmpeg ca-certificates \
    && pip3 install --break-system-packages --no-cache-dir yt-dlp \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app

# تثبيت الاعتمادات أولاً (طبقة مخبأة عند إعادة البناء)
COPY package.json ./
RUN npm install --no-audit --no-fund

COPY . .
RUN npm run build

EXPOSE 3000
CMD ["npm", "run", "start"]
