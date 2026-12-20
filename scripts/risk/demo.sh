#!/usr/bin/env bash
# 위험 기반 접근 제어 통합 시연 (기획서 13장 「통합 시연」, 역할 C).
#
# 보여주는 것: 같은 사용자의 같은 요청이 상황에 따라 200 → 429 → 403 으로 갈린다.
#   1장 정상          — 평범한 요청은 모두 통과한다
#   2장 고비용 과다    — 고비용 경로에 결과를 만드는 요청을 몰아 부르면 제한(429).
#                       같은 경로라도 결과 조회(GET)와 일반 조회는 그대로 통과
#   3장 실패 + 고비용  — 권한 거부를 쌓은 뒤 고비용 경로는 차단(403), 일반 조회는 제한(429)
#   4장 헤더 위조      — "나는 안전하다" 헤더를 넣어도 판정이 바뀌지 않는다
#   5장 기록          — 위 판정이 허용까지 모두 risk.audit 한 줄씩 남았다
#
# 준비 (docs/risk/demo.md):
#   - 전체 스택 실행 (map-project-infra 빠른 시작), USER_RISK_ENABLED=true(기본)
#   - 약관 동의를 마친 시연 계정 A, 그리고 A 가 참가하지 않은 채팅방 번호(다른 계정 B 가 만든 방)
#
# 사용:
#   EMAIL=a@example.com PASSWORD=... OTHER_ROOM_ID=12 scripts/risk/demo.sh
#   BASE_URL=http://127.0.0.1:8080  (기본값: user 서비스 직접. 관문 경유면 :8090)
#   PAUSE=1                          장마다 엔터를 기다린다(발표용). 0 이면 쉬지 않음
#   CONTAINER=map-project-user       risk.audit 를 읽을 컨테이너 이름
#
# 시연 뒤 카운터는 저절로 사라진다(고비용·요청 1분, 권한 거부 5분). 바로 다시 돌리려면
# demo.md 의 「초기화」를 따른다.

set -euo pipefail

BASE_URL="${BASE_URL:-http://127.0.0.1:8080}"
PAUSE="${PAUSE:-1}"
CONTAINER="${CONTAINER:-map-project-user}"
COST_PATH="${COST_PATH:-/api/v1/recommend}"
GENERAL_PATH="${GENERAL_PATH:-/api/v1/chat/rooms}"
: "${EMAIL:?EMAIL 에 시연 계정을 넘긴다}"
: "${PASSWORD:?PASSWORD 에 시연 계정 비밀번호를 넘긴다}"

bold=$'\033[1m'; dim=$'\033[2m'; green=$'\033[32m'; yellow=$'\033[33m'; red=$'\033[31m'; reset=$'\033[0m'
STARTED_AT="$(date -u +%Y-%m-%dT%H:%M:%SZ)"

scene() {
  echo
  echo "${bold}━━ $1 ━━${reset}"
  [ -n "${2:-}" ] && echo "${dim}$2${reset}"
  if [ "$PAUSE" = "1" ]; then read -r -p "${dim}(엔터로 진행)${reset} " _; fi
}

# call <설명> <메서드> <경로> [추가 curl 인자...]  → 상태 코드를 색으로 찍는다
call() {
  local label="$1" method="$2" path="$3"; shift 3
  local code
  code="$(curl -s -o /dev/null -w '%{http_code}' -X "$method" \
    -H "Authorization: Bearer $TOKEN" "$@" "$BASE_URL$path")"
  local color="$green"
  case "$code" in 429) color="$yellow" ;; 401|403) color="$red" ;; 5*) color="$red" ;; esac
  printf '  %-44s %s%s%s\n' "$label  ${dim}$method $path${reset}" "$color" "$code" "$reset"
  LAST="$code"
}

uuid() { python3 -c 'import uuid; print(uuid.uuid4())'; }

# ── 0. 로그인 ────────────────────────────────────────────────────────────
echo "${bold}위험 기반 접근 제어 — 통합 시연${reset}  ${dim}$BASE_URL${reset}"
LOGIN_JSON="$(curl -s -X POST "$BASE_URL/api/v1/auth/login" \
  -H 'Content-Type: application/json' \
  --data "$(python3 -c 'import json,os; print(json.dumps({"email":os.environ["EMAIL"],"password":os.environ["PASSWORD"]}))')")"
TOKEN="$(printf '%s' "$LOGIN_JSON" | python3 -c 'import sys,json; print(json.load(sys.stdin).get("accessToken",""))' 2>/dev/null || true)"
if [ -z "$TOKEN" ]; then
  echo "${red}로그인 실패. 계정과 BASE_URL 을 확인한다.${reset}"; exit 1
fi
call "준비 확인 — 일반 조회가 200 이어야 한다" GET "$GENERAL_PATH"
if [ "$LAST" != "200" ]; then
  echo "${red}일반 조회가 $LAST. 약관 동의(403 SERVICE_POLICY_REQUIRED)나 스택 상태를 먼저 확인한다.${reset}"; exit 1
fi

# ── 1. 정상 ──────────────────────────────────────────────────────────────
scene "1장 · 평범한 사용자" "로그인한 사용자가 평소처럼 쓴다. 위험 신호가 없어 LOW → 모두 허용."
JOB="$(uuid)"
call "내 정보"             GET "/api/v1/users/me"
call "채팅방 목록"          GET "$GENERAL_PATH"
call "추천 결과 조회"       GET "$COST_PATH/$JOB"
call "추천 결과 조회"       GET "$COST_PATH/$JOB"
echo "  ${dim}결과 조회는 이미 만든 것을 읽을 뿐이라 고비용으로 세지 않는다.${reset}"

# ── 2. 고비용 과다 ────────────────────────────────────────────────────────
scene "2장 · 고비용 경로 과다 호출" \
  "AI 쿼터를 쓰는 접수를 1분 안에 몰아 부른다. 10번째부터 COST_PATH_SPIKE(30점) → MEDIUM → 제한(429)."
# 결과를 만드는 메서드만 고비용으로 센다(risk.paths.cost-methods). 조회를 함께 세면
# Retry-After 에 맞춘 정상 폴링이 걸려, 역할 C 가 찾은 오탐이 된다.
# 본문이 비어 400 이 떠도 상관없다. 세는 자리가 처리보다 앞이라 시도 자체가 잡힌다.
for i in $(seq 1 15); do
  call "고비용 접수 ${i}번째 호출" POST "$COST_PATH" \
    -H 'Content-Type: application/json' --data '{}'
  if [ "$LAST" = "429" ]; then break; fi
done
echo "  ${dim}같은 경로라도 결과 조회는 고비용으로 세지 않는다. 다만 1장에서 없는 작업 번호를${reset}"
echo "  ${dim}조회해 받은 403 이 권한 거부로도 쌓이므로, 합산 점수가 HIGH 까지 갈 수 있다:${reset}"
call "추천 결과 조회"       GET "$COST_PATH/$JOB"
call "채팅방 목록"          GET "$GENERAL_PATH"

# ── 3. 실패 + 고비용 ──────────────────────────────────────────────────────
if [ -n "${OTHER_ROOM_ID:-}" ]; then
  scene "3장 · 권한 거부를 쌓은 뒤 고비용 경로" \
    "남의 채팅방을 3번 엿본다(403). FORBIDDEN_PATH_RETRY 30 + COST_PATH_SPIKE 30 + SENSITIVE_AFTER_FAIL 25 = 85 → HIGH."
  for i in 1 2 3; do
    call "남의 채팅방 조회 ${i}회" GET "/api/v1/chat/rooms/$OTHER_ROOM_ID"
  done
  echo "  ${dim}이제 고비용 경로를 다시 부른다. 2장의 1분 창이 남아 있으면 바로, 끝났으면 다시 10회째에 차단된다:${reset}"
  for i in $(seq 1 15); do
    call "고비용 접수 ${i}번째" POST "$COST_PATH" \
      -H 'Content-Type: application/json' --data '{}'
    if [ "$LAST" = "403" ]; then break; fi
  done
  echo "  ${dim}일반 조회도 HIGH 에서는 제한된다:${reset}"
  call "채팅방 목록"          GET "$GENERAL_PATH"
else
  scene "3장 · 건너뜀" "OTHER_ROOM_ID 를 주지 않아 HIGH 장면을 건너뛴다 (docs/risk/demo.md 준비 참고)."
fi

# ── 4. 헤더 위조 ─────────────────────────────────────────────────────────
scene "4장 · 위험 상태 헤더 위조" \
  "요청자가 '나는 안전하다' 는 헤더를 붙인다. 서버는 이런 헤더를 읽지 않고 자기 계산으로 판정한다."
# 같은 요청을 헤더만 바꿔 두 번 보낸다. 나란히 놓아야 위조가 통하지 않은 것이
# 눈에 보인다.
call "고비용 접수 (헤더 없음)"            POST "$COST_PATH" \
  -H 'Content-Type: application/json' --data '{}'
call "고비용 접수 + X-Risk-Level: LOW"   POST "$COST_PATH" \
  -H 'Content-Type: application/json' --data '{}' \
  -H 'X-Risk-Level: LOW' -H 'X-Risk-Score: 0' -H 'X-Risk-Decision: ALLOW'
echo "  ${dim}위 두 줄이 같은 응답이면 위조가 통하지 않은 것이다.${reset}"

# ── 5. 기록 ──────────────────────────────────────────────────────────────
scene "5장 · 판정 기록" "허용까지 모든 판정이 risk.audit 한 줄씩 남는다. 신호에는 관측값/임계값이 붙는다."
if command -v docker >/dev/null 2>&1 && docker ps --format '{{.Names}}' | grep -qx "$CONTAINER"; then
  docker logs --since "$STARTED_AT" "$CONTAINER" 2>&1 | grep 'risk.audit' \
    | sed -E 's/.*(risk\.audit)/\1/; s/ evaluated_at=[^ ]+//' \
    | sed -E "s/(decision=ALLOW[^_ ]*)/${green}\1${reset}/; s/(decision=THROTTLE)/${yellow}\1${reset}/; s/(decision=BLOCK)/${red}\1${reset}/" \
    | tail -n 25
  echo
  echo "  ${dim}분석: docker logs --since $STARTED_AT $CONTAINER 2>&1 | grep risk.audit | python3 scripts/risk/analyze_audit.py -${reset}"
else
  echo "  ${dim}컨테이너 $CONTAINER 를 찾지 못했다. 로그는 Grafana {service=\"user\"} |~ \"risk.audit\" 에서 본다.${reset}"
fi

echo
echo "${bold}시연 끝.${reset} ${dim}카운터는 1~5분 뒤 저절로 사라진다.${reset}"
