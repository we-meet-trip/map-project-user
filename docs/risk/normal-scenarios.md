# 정상 사용자 시나리오 목록 (오탐 기준)

위험 기반 접근 제어(기획서 9-1, 17-5 #3)에서 "오탐 0건"을 말하려면 무엇이 정상인지부터 고정해야 한다. 이 문서가 그 기준 목록이다.

- 집행 전후로 **이 목록을 똑같이** 돌리고, 판정이 THROTTLE 이나 BLOCK 이 된 요청을 오탐으로 센다.
- 오탐이 나오면 임계값이나 경로 분류를 조정하고, 아래 「조정 내역」에 남긴다.
- 정책 판: `v1` (`RiskProperties` 기본값). 임계값을 바꾸면 각 시나리오의 「예상 카운터」를 다시 계산한다.

## 판정에 쓰이는 값 (v1)

| 신호 | 세는 것 | 창 | 발동 | 점수 |
|---|---|---|---|---|
| `AUTH_FAIL_BURST` | 거절된 토큰(만료·폐기) | 5분 | 5회 이상 | 35 |
| `FORBIDDEN_PATH_RETRY` | 403 응답 | 5분 | 3회 이상 | 30 |
| `COST_PATH_SPIKE` | `/api/v1/recommend/**`, `/api/v1/trip/**` 요청 (메서드 무관) | 1분 | 10회 이상 | 30 |
| `REQUEST_RATE_SPIKE` | 나머지 `/api/v1/**` 요청 | 1분 | 60회 이상 | 15 |
| `SENSITIVE_AFTER_FAIL` | 위 두 실패 신호 중 하나 + 고비용 경로 | 파생 | — | 25 |

LOW 0~29, MEDIUM 30~59, HIGH 60~100. 고비용 경로는 MEDIUM 에서 THROTTLE(429), HIGH 에서 BLOCK(403)이다. 일반 조회는 HIGH 에서만 THROTTLE 이다.

## 시나리오

모두 로그인한 사용자 한 명이 앱을 평소대로 쓰는 흐름이다. 「예상 카운터」는 1분 창 안의 최댓값이다.

| # | 흐름 | 요청 | 예상 카운터 | 기대 판정 | v1 결과 |
|---|---|---|---|---|---|
| N1 | 앱 열기 → 장소 검색 → 날씨 확인 | `GET /places/search` ×3, `GET /weather/forecast`, `GET /users/me` | 일반 5 | 전부 ALLOW | ✅ ALLOW |
| N2 | **추천 받기 (비동기)** — 접수 후 결과가 나올 때까지 조회 | `POST /recommend` 1회 + `GET /recommend/{jobId}` 3초마다 (`Retry-After: 3`) | 고비용 = 1 + 경과초÷3 | 전부 ALLOW | ❌ **27초를 넘기면 THROTTLE** (아래 「알려진 오탐」) |
| N3 | 추천 결과 다시 탐색 | `POST /recommend/{jobId}/research` 1회 + 조회 | 고비용 N2 와 합산 | 전부 ALLOW | N2 와 같은 창이면 더 빨리 THROTTLE |
| N4 | 동기 일정 생성 | `POST /trip/generate` 1회 (최대 110초 대기) | 고비용 1 | ALLOW | ✅ ALLOW |
| N5 | 일정 저장 → 열기 → 출발 | `POST /schedules`, `GET /schedules/{id}`, `POST /schedules/{id}/start` | 일반 3 | 전부 ALLOW | ✅ ALLOW |
| N6 | 채팅방 사용 | `GET /chat/rooms`, `GET /chat/rooms/{id}/messages`, `POST .../messages` ×10, `POST .../read` | 일반 13 | 전부 ALLOW | ✅ ALLOW |
| N7 | 토큰 만료 후 재발급 | 만료 토큰으로 요청 1회 → `POST /auth/token/refresh` → 다시 요청 | 실패 1 (인증 경로는 세지 않음) | ALLOW | ✅ ALLOW |

N1, N2, N5 는 `RiskScenarioTest` 의 시나리오 1 과 오탐 재현 테스트에 코드로 들어가 있다.

## 알려진 오탐

### N2 — 추천 결과 조회가 고비용 경로로 세어진다

- **원인**: `GET /api/v1/recommend/{jobId}` 는 결과를 읽기만 하는데 `/api/v1/recommend` 접두사라 고비용 카운터를 올린다. 앱은 `Retry-After: 3` 에 맞춰 3초마다 조회한다(`docs/architecture.md`).
- **결과**: 접수 1회 + 조회 9회 = 10회에 닿는 시점(접수 후 약 27초)부터 `COST_PATH_SPIKE(10/10)` → 30점 MEDIUM → **THROTTLE 429**. agent 시간 상한이 60초라 추천이 조금만 느려도 정상 사용자가 막힌다.
- **더 나쁜 점**: 카운터는 집행 전에 올라가므로, 429 를 받은 조회도 계속 센다. 앱이 계속 조회하면 1분 창이 끝날 때까지 THROTTLE 이 이어진다.
- **재현**: `RiskScenarioTest.오탐_재현_추천_결과를_3초마다_조회하면_10번째_요청부터_제한된다`
- **조정 후보** (A 가 정한다):
  1. 결과 조회(`GET /recommend/{jobId}`)는 고비용에서 빼고 일반으로 센다. 막으려는 공격(쿼터 소진)은 접수(`POST`)에서 일어나므로 가장 정확하다.
  2. 고비용 카운터를 `POST` 만 세게 한다.
  3. 임계값을 올린다 (60초 동안 3초 조회면 21회). 공격 탐지도 그만큼 느려져 권하지 않는다.

## 함께 본 것 (오탐은 아님)

- **차단 응답도 403 으로 세어진다.** BLOCK 이 돌려주는 403 을 관측 인터셉터가 `FORBIDDEN_PATH_RETRY` 카운터에 더한다. 이미 HIGH 인 주체라 판정은 그대로지만, 차단된 사용자가 세 번 재시도하면 5분 동안 권한 거부 신호가 붙어 있다. 의도한 동작인지 A·B 가 확인할 것.

## 로그 수집 절차 (실제 스택)

1. develop 최신(감사 순서 수정 #11 포함)으로 스택을 띄운다.
2. 테스트 계정으로 로그인해 N1 → N7 을 위 순서대로 한 번씩 돌린다. N2 는 추천이 끝날 때까지 기다린다.
3. `risk.audit` 줄만 모은다.
   ```bash
   docker logs map-project-user 2>&1 | grep risk.audit > audit.log
   ```
   또는 Grafana 에서 `{service="user"} |~ "risk.audit"` 검색 후 내려받는다.
4. `decision=THROTTLE` 이나 `decision=BLOCK` 인 줄이 오탐이다. 시나리오 번호와 함께 이 문서의 「알려진 오탐」에 적는다.

## 조정 내역

| 날짜 | 정책 판 | 무엇을 | 왜 | 확인 |
|---|---|---|---|---|
| — | v1 | (아직 없음) | | |
