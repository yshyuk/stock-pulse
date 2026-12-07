#!/bin/bash
#
# analyze-report.sh 공용 경고(ops) 라우팅 시험 — 프롬프트 파일 없음 → ops 로만 1건.
# Gradle 에는 연결돼 있지 않다. 직접 실행: bash deploy/tests/analyze-report-ops.sh
# 네트워크·실제 토큰 없이 로컬 가짜 서버(127.0.0.1)와 가짜 값만 쓴다.
set -u

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SCRIPT="$HERE/../analyze-report.sh"
TMP="$(mktemp -d)"
SRV_PID=""
cleanup() { [ -n "$SRV_PID" ] && kill "$SRV_PID" 2>/dev/null; rm -rf "$TMP"; }
trap cleanup EXIT

# 요청 경로를 한 줄씩 기록하는 가짜 서버 (포트는 OS 가 고른다)
cat > "$TMP/server.py" <<'PY'
import http.server, sys
LOG = sys.argv[1]
class H(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0)))
        with open(LOG + ".body", "ab") as f:
            f.write(body + b"\n")
        with open(LOG, "a") as f:
            f.write(self.path + "\n")
        self.send_response(200); self.end_headers()
        self.wfile.write(b'{"ok":true}')
    def log_message(self, *a): pass
s = http.server.HTTPServer(("127.0.0.1", 0), H)
print(s.server_address[1], flush=True)
s.serve_forever()
PY
: > "$TMP/requests.log"
python3 "$TMP/server.py" "$TMP/requests.log" > "$TMP/port" &
SRV_PID=$!
for _ in $(seq 50); do [ -s "$TMP/port" ] && break; sleep 0.1; done
PORT="$(cat "$TMP/port")"

# 평일 날짜의 리포트와 가짜 claude (버전만 출력)
mkdir -p "$TMP/reports"
echo "# report" > "$TMP/reports/2026-12-02.md"
printf '#!/bin/sh\necho fake-1.0\n' > "$TMP/claude"; chmod +x "$TMP/claude"

env -i PATH="$PATH" HOME="$TMP" \
    STOCKPULSE_REPORT_DIR="$TMP/reports" CLAUDE_BIN="$TMP/claude" \
    ANALYSIS_PROMPT_FILE="$TMP/missing-prompt.md" \
    TELEGRAM_API_BASE="http://127.0.0.1:$PORT" \
    TELEGRAM_BOT_TOKEN="own-token" TELEGRAM_CHAT_ID="1" \
    OPS_TELEGRAM_BOT_TOKEN="ops-token" OPS_TELEGRAM_CHAT_ID="2" \
    bash "$SCRIPT" 2026-12-02 > "$TMP/out.log" 2>&1
rc=$?

fail=0
check() { if [ "$2" != "$3" ]; then echo "FAIL: $1 (기대 '$3', 실제 '$2')"; fail=1; else echo "ok: $1"; fi; }
check "종료 코드 1" "$rc" "1"
check "ops 로 1건" "$(grep -c '^/botops-token/sendMessage$' "$TMP/requests.log")" "1"
check "자기 채널로 0건" "$(grep -c 'own-token' "$TMP/requests.log")" "0"
check "로그에 토큰 없음" "$(grep -c -e 'ops-token' -e 'own-token' "$TMP/out.log")" "0"

# 로케일 없음(env -i) + 1000자 넘는 한글 메시지 → 잘린 본문이 유효한 UTF-8 이고 1000자 이하
: > "$TMP/requests.log"; rm -f "$TMP/requests.log.body"
LONGDIR="$(python3 -c 'print("/".join(["가"*100]*15))')"   # 존재하지 않는 경로 (1500자 한글)
env -i PATH="$PATH" HOME="$TMP" \
    STOCKPULSE_REPORT_DIR="$TMP/reports" CLAUDE_BIN="$TMP/claude" \
    ANALYSIS_PROMPT_FILE="$TMP/$LONGDIR/missing.md" \
    TELEGRAM_API_BASE="http://127.0.0.1:$PORT" \
    OPS_TELEGRAM_BOT_TOKEN="ops-token" OPS_TELEGRAM_CHAT_ID="2" \
    bash "$SCRIPT" 2026-12-02 > "$TMP/out2.log" 2>&1
check "긴 한글: ops 로 전송" "$(grep -c '^/botops-token/sendMessage$' "$TMP/requests.log")" "1"
result="$(python3 - "$TMP/requests.log.body" <<'PY'
import sys, urllib.parse
raw = open(sys.argv[1], "rb").read().strip()
try:
    q = urllib.parse.parse_qs(raw.decode("utf-8"), strict_parsing=True)
    text = q["text"][0]   # 한글·기호만이라 HTML escape 로 길이가 늘지 않는다
    print("ok" if len(text) == 1000 and "\ufffd" not in text else "bad:%d" % len(text))
except Exception as e:
    print("bad:" + type(e).__name__)
PY
)"
check "긴 한글: 유효한 UTF-8·길이 제한" "$result" "ok"
[ "$fail" = 0 ] || { cat "$TMP/out.log"; exit 1; }
