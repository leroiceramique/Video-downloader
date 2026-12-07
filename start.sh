#!/bin/bash
# ═══════════════════════════════════════════════════════════════
# إقلاع الخدمة الموحّدة:
#   - البوت في الخلفية (فحص Flask الداخلي على منفذ منفصل)
#   - الويب Next.js في المقدمة على منفذ Render ($PORT)
# فحص الصحة الرسمي عند Render: /api/health على الويب
# ═══════════════════════════════════════════════════════════════
set -e

# 1) البوت في الخلفية — منفذ داخلي منفصل حتى لا يتعارض مع الويب
#    (bot.py يقرأ PORT لفحص Flask الداخلي فقط، وليس منفذاً عاماً)
env PORT="${BOT_INTERNAL_PORT:-19090}" python3 -u /app/bot.py &
BOT_PID=$!

# 2) الويب في المقدمة على منفذ Render
cd /app/webapp
PORT="${PORT:-3000}" npm run start &
WEB_PID=$!

# 3) تنظيف عند استقبال SIGTERM من Render (إعادة نشر / إيقاف)
cleanup() {
  kill "$BOT_PID" "$WEB_PID" 2>/dev/null || true
}
trap cleanup TERM INT

echo "[START] Bot flask (internal) : ${BOT_INTERNAL_PORT:-19090}"
echo "[START] Web Next.js           : ${PORT:-3000}"

# 4) انتظر انتهاء إحدى العمليتين — إن سقطت واحدة تُعاد الحاوية كاملة
wait -n
echo "[EXIT] One of the processes stopped — restarting service..."
exit 1
