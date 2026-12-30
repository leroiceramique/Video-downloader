#!/bin/bash
# ═══════════════════════════════════════════════════════════════
# إقلاع الخدمة الموحّدة:
#   - البوت في الخلفية (فحص Flask الداخلي على منفذ منفصل)
#   - الويب Next.js في المقدمة على منفذ Render ($PORT)
# فحص الصحة الرسمي عند Render: /api/health على الويب
#
# تشخيص 409 Conflict: كل خطوة تُطبع بطابع UTC + PID،
# وعند موت إحدى العمليتين تُقتل الباقية فوراً (trap EXIT)
# حتى لا يبقى بوت حي يتقاطع مع الحاوية البديلة.
# ═══════════════════════════════════════════════════════════════
set -e

log() { echo "[$(date -u +%Y-%m-%dT%H:%M:%SZ)] $*"; }

# 1) البوت في الخلفية — منفذ داخلي منفصل حتى لا يتعارض مع الويب
#    (bot.py يقرأ PORT لفحص Flask الداخلي فقط، وليس منفذاً عاماً)
env PORT="${BOT_INTERNAL_PORT:-19090}" python3 -u /app/bot.py &
BOT_PID=$!
log "BOT LAUNCHED pid=${BOT_PID}"

# 2) الويب في المقدمة على منفذ Render
cd /app/webapp
PORT="${PORT:-3000}" npm run start &
WEB_PID=$!
log "WEB LAUNCHED pid=${WEB_PID}"

# 3) تنظيف عند SIGTERM من Render (إعادة نشر / إيقاف) وعند أي خروج:
#    دون trap EXIT كانت العملية الباقية تظل حية بعد exit 1
#    لحظة إعادة إنشاء الحاوية — نافذة تداخل getUpdates حقيقية.
cleanup() {
  log "CLEANUP: killing bot(${BOT_PID}) web(${WEB_PID})"
  kill "$BOT_PID" "$WEB_PID" 2>/dev/null || true
}
trap cleanup EXIT TERM INT

log "START Bot flask (internal) : ${BOT_INTERNAL_PORT:-19090}"
log "START Web Next.js          : ${PORT:-3000}"

# 4) انتظر انتهاء إحدى العمليتين — إن سقطت واحدة تُعاد الحاوية كاملة
#    (|| true حتى يُطبع سبب الخروج قبل exit مهما كان رمز الخروج)
wait -n || true
log "EXIT: one of the processes stopped (bot=${BOT_PID} web=${WEB_PID}) — restarting service..."
exit 1
