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
        with open(LOG + ".all", "ab") as f:
            f.write(self.path.encode() + b"\t" + body.replace(b"\n", b"\\n") + b"\n")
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

# ── 경보 양식 (모든 저장소 공통) ──────────────────────────────────────────────
# 포맷 함수만 스크립트에서 뽑아 직접 시험한다(스크립트는 source 하면 바로 실행되므로).
extract_fn() { sed -n "/^$1() {/,/^}/p" "$SCRIPT"; }
eval "$(extract_fn alert_form)"
eval "$(extract_fn alert_silent)"

golden="$(alert_form danger stock-api '스케줄러 오류 반복' '평가 루프가 예외로 멈춤' 'IllegalStateException: boom' '2026-12-11T00:12:00Z' '/data/stock-api/log/app.log' '')"
expected="$(printf '%s\n' '🚨 위험 · stock-api · 스케줄러 오류 반복' '평가 루프가 예외로 멈춤' '' '무슨 일: IllegalStateException: boom' '언제: 2026-12-11 09:12 KST' '볼 곳: /data/stock-api/log/app.log')"
check "고정 예시(UTC 입력 → KST)" "$golden" "$expected"

check "빈 칸 생략: 1행만" "$(alert_form caution stock-pulse '키워드' '' '' '' '' '')" "⚠️ 주의 · stock-pulse · 키워드"
check "빈 칸 생략: 요약만(빈 줄 없음)" "$(alert_form recovery stock-pulse '키워드' '요약' '' '' '' '')" "$(printf '%s\n%s' '✅ 복구 · stock-pulse · 키워드' '요약')"
dflt="$(AF_NOW=2026-12-11T15:30:00Z alert_form danger stock-pulse 'k' '' 'x' '' '' '')"
check "언제 기본값 = 보내는 시각(KST)" "$dflt" "$(printf '%s\n\n%s\n%s' '🚨 위험 · stock-pulse · k' '무슨 일: x' '언제: 2026-12-12 00:30 KST')"
long="$(python3 -c 'print("가"*1500)')"
trunc="$(alert_form danger stock-pulse '긴 글' '둘째 줄' "$long" '2026-12-11T00:12:00Z' '' '')"
check "절단: 1000자·끝 …" "$(python3 -c 'import sys; t=sys.argv[1]; print(len(t)==1000 and t.endswith("…"))' "$trunc")" "True"
check "절단: 1·2행 보존" "$(printf '%s' "$trunc" | head -n 2)" "$(printf '%s\n%s' '🚨 위험 · stock-pulse · 긴 글' '둘째 줄')"
check "danger 는 소리" "$(alert_silent danger && echo silent || echo loud)" "loud"
check "caution 은 무음" "$(alert_silent caution && echo silent || echo loud)" "silent"
check "recovery 는 무음" "$(alert_silent recovery && echo silent || echo loud)" "silent"

# 전송: 2차 분석 실패(프롬프트 파일 없음) → ops 텔레그램(평문·소리) + ops 디스코드(embed·색)
: > "$TMP/requests.log"; rm -f "$TMP/requests.log.body" "$TMP/requests.log.all"
env -i PATH="$PATH" HOME="$TMP" \
    STOCKPULSE_REPORT_DIR="$TMP/reports" CLAUDE_BIN="$TMP/claude" \
    ANALYSIS_PROMPT_FILE="$TMP/missing-prompt.md" \
    TELEGRAM_API_BASE="http://127.0.0.1:$PORT" \
    TELEGRAM_BOT_TOKEN="own-token" TELEGRAM_CHAT_ID="1" \
    OPS_TELEGRAM_BOT_TOKEN="ops-token" OPS_TELEGRAM_CHAT_ID="2" \
    OPS_DISCORD_WEBHOOK_URL="http://127.0.0.1:$PORT/ops-hook" \
    bash "$SCRIPT" 2026-12-02 > "$TMP/out3.log" 2>&1
req() { python3 - "$TMP/requests.log.all" "$1" "$2" <<'PY'
import sys, json, urllib.parse
path, want, mode = sys.argv[1:4]
for line in open(path, "rb").read().decode().split("\n"):
    if not line: continue
    p, _, body = line.partition("\t")
    if p != want: continue
    if mode == "tg":
        q = urllib.parse.parse_qs(body)
        print("first=" + q["text"][0].split("\n")[0])
        print("parse_mode=" + str("parse_mode" in q))
        print("disable_notification=" + str("disable_notification" in q))
    else:
        j = json.loads(body)
        e = j["embeds"][0]
        print("title=" + e["title"])
        print("color=" + str(e["color"]))
        print("flags=" + str("flags" in j))
        print("content=" + str("content" in j))
        print("desc_first=" + e["description"].split("\n")[0])
PY
}
tg="$(req /botops-token/sendMessage tg)"
check "TG 1행(위험·근원·키워드)" "$(echo "$tg" | grep '^first=')" "first=🚨 위험 · stock-pulse · 2차 분석 실패"
check "TG parse_mode 없음" "$(echo "$tg" | grep '^parse_mode=')" "parse_mode=False"
check "TG 위험은 소리(disable_notification 없음)" "$(echo "$tg" | grep '^disable_notification=')" "disable_notification=False"
dc="$(req /ops-hook dc)"
check "Discord embed 제목" "$(echo "$dc" | grep '^title=')" "title=🚨 위험 · stock-pulse · 2차 분석 실패"
check "Discord 색 15022389" "$(echo "$dc" | grep '^color=')" "color=15022389"
check "Discord 위험은 flags 없음" "$(echo "$dc" | grep '^flags=')" "flags=False"
check "Discord embed 는 content 없음" "$(echo "$dc" | grep '^content=')" "content=False"
check "Discord description 이 요약부터" "$(echo "$dc" | grep '^desc_first=')" "desc_first=2026-12-02 리포트"
check "ops 있으면 자기 채널 0건" "$(grep -c 'own-token' "$TMP/requests.log")" "0"

# OPS 가 비면 자기 채널로, 같은 경보 글(embed 아님)
: > "$TMP/requests.log"; rm -f "$TMP/requests.log.body" "$TMP/requests.log.all"
env -i PATH="$PATH" HOME="$TMP" \
    STOCKPULSE_REPORT_DIR="$TMP/reports" CLAUDE_BIN="$TMP/claude" \
    ANALYSIS_PROMPT_FILE="$TMP/missing-prompt.md" \
    TELEGRAM_API_BASE="http://127.0.0.1:$PORT" \
    TELEGRAM_BOT_TOKEN="own-token" TELEGRAM_CHAT_ID="1" \
    DISCORD_WEBHOOK_URL="http://127.0.0.1:$PORT/own-hook" \
    bash "$SCRIPT" 2026-12-02 > "$TMP/out4.log" 2>&1
tg="$(req /botown-token/sendMessage tg)"
check "폴백 TG 도 경보 1행" "$(echo "$tg" | grep '^first=')" "first=🚨 위험 · stock-pulse · 2차 분석 실패"
check "폴백 TG 평문" "$(echo "$tg" | grep '^parse_mode=')" "parse_mode=False"
check "폴백 Discord 는 content(embeds 아님)" "$(python3 - "$TMP/requests.log.all" <<'PY'
import sys, json
for line in open(sys.argv[1], "rb").read().decode().split("\n"):
    p, _, b = line.partition("\t")
    if p == "/own-hook":
        j = json.loads(b); print("embeds" not in j and j["content"].startswith("🚨 위험 · stock-pulse · 2차 분석 실패"))
PY
)" "True"

# 2차 분석 성공 → 파일 캡션이 리포트 머리줄, 무음
printf '#!/bin/sh\necho analysis-body\n' > "$TMP/claude2"; chmod +x "$TMP/claude2"
echo "prompt" > "$TMP/prompt.md"
: > "$TMP/requests.log"; rm -f "$TMP/requests.log.body" "$TMP/requests.log.all"
env -i PATH="$PATH" HOME="$TMP" \
    STOCKPULSE_REPORT_DIR="$TMP/reports" CLAUDE_BIN="$TMP/claude2" \
    ANALYSIS_PROMPT_FILE="$TMP/prompt.md" \
    TELEGRAM_API_BASE="http://127.0.0.1:$PORT" \
    TELEGRAM_BOT_TOKEN="own-token" TELEGRAM_CHAT_ID="1" \
    DISCORD_WEBHOOK_URL="http://127.0.0.1:$PORT/own-hook" \
    bash "$SCRIPT" 2026-12-02 > "$TMP/out5.log" 2>&1
check "캡션(TG)" "$(grep -c '📊 리포트 · stock-pulse · 2026-12-02 2차 분석' "$TMP/requests.log.body")" "1"
check "캡션(Discord)" "$(python3 - "$TMP/requests.log.all" <<'PY'
import sys, re, json
for line in open(sys.argv[1], "rb").read().decode().split("\n"):
    p, _, b = line.partition("\t")
    if p == "/own-hook":
        m = re.search(r'(\{"content".*?\})', b)
        print(json.loads(m.group(1))["content"])
PY
)" "📊 리포트 · stock-pulse · 2026-12-02 2차 분석"
check "캡션 TG 무음" "$(grep -c 'disable_notification' "$TMP/requests.log.body")" "1"
check "캡션 Discord 무음 flags" "$(grep -c '4096' "$TMP/requests.log.body")" "1"

[ "$fail" = 0 ] || { cat "$TMP/out.log"; exit 1; }
