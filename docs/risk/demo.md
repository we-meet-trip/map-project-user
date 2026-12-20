# 통합 시연 대본

기획서 13장 「통합 시연」, 14장 「성과가 눈에 보인다 — 같은 요청인데 상황에 따라 결과가 달라진다」. 역할 C.

스크립트 `scripts/risk/demo.sh` 가 실제 스택에 요청을 보내고, 장마다 응답 코드를 색으로 보여 준다(초록 200·202 / 노랑 429 / 빨강 403). 마지막 장에서 `risk.audit` 기록을 그대로 띄운다. 약 3분.

## 준비 (시연 전날)

1. [map-project-infra](https://github.com/we-meet-trip/map-project-infra) 빠른 시작대로 전체 스택을 띄운다. user 는 develop 최신, `USER_RISK_ENABLED` 는 기본값(켜짐) 그대로.
2. **계정 두 개**를 만들고 둘 다 약관 동의를 마친다. 약관을 안 마치면 모든 요청이 `403 SERVICE_POLICY_REQUIRED` 로 막혀 위험 판정까지 가지 않는다.
   - A: 시연 계정
   - B: 채팅방 하나를 만들어 둔다. 그 방 번호가 `OTHER_ROOM_ID` 다. A 는 이 방에 참가하지 않는다.
3. 리허설을 한 번 돌린다. 리허설 뒤에는 「초기화」를 하거나 5분 기다린다.

```bash
cd map-project-user
EMAIL=a@example.com PASSWORD='...' OTHER_ROOM_ID=12 scripts/risk/demo.sh
```

| 환경변수 | 기본값 | 뜻 |
|---|---|---|
| `BASE_URL` | `http://127.0.0.1:8080` | user 서비스 직접. 관문 경유면 `:8090` |
| `PAUSE` | `1` | 장마다 엔터를 기다린다. 리허설은 `0` |
| `CONTAINER` | `map-project-user` | 5장에서 로그를 읽을 컨테이너 |
| `COST_PATH` | `/api/v1/recommend` | 2·3장에서 부를 고비용 경로 (아래 「주의」) |

필요한 것: `bash`, `curl`, `python3`, `docker`(5장). AI 쿼터는 쓰지 않는다 — 고비용 경로로 없는 추천 번호를 조회하므로 모델을 부르지 않고 202 만 돌아온다.

## 장별 대본

### 1장 · 평범한 사용자 — 전부 초록

> 로그인한 사용자가 평소처럼 앱을 씁니다. 위험 신호가 하나도 없어 LOW, 모두 통과합니다.

예상: `내 정보 200`, `채팅방 목록 200`, `추천 결과 조회 202` ×2

### 2장 · 고비용 경로 과다 호출 — 노랑

> 모의해킹에서 실증한 공격입니다. 계정 하나로 AI 쿼터를 쓰는 경로를 몰아 부르면 서비스 전체의 추천이 멈췄습니다. 이제는 1분에 10번째 호출부터 COST_PATH_SPIKE 신호가 30점을 더해 MEDIUM 이 되고, 고비용 경로는 429 로 제한됩니다.
>
> 그런데 같은 사용자의 채팅방 목록은 그대로 열립니다. 점수만 보지 않고 자원의 민감도를 함께 보기 때문입니다.

예상: 202 가 이어지다 1장 2번 포함 10번째에 `429`, 이어서 `채팅방 목록 200`

### 3장 · 권한 거부를 쌓은 뒤 — 빨강

> 이번엔 남의 채팅방을 세 번 엿봅니다(403). 권한 거부 반복 30점, 고비용 과다 30점, 그리고 실패한 주체가 곧바로 비싼 경로를 부르는 조합에 25점, 합계 85점 HIGH 입니다.
>
> 아까 202 를 받던 바로 그 요청이 이제 403 으로 차단됩니다. 일반 조회도 HIGH 에서는 제한됩니다.

예상: `남의 채팅방 조회 403` ×3 → `추천 결과 조회 403` → `채팅방 목록 429`

### 4장 · 헤더 위조 — 그대로 빨강

> 공격자가 "나는 안전하다" 는 헤더를 붙여 봅니다. 판정은 서버가 토큰과 카운터로 직접 계산하고, 요청이 보낸 위험 헤더는 읽지 않습니다. 결과는 그대로 403 입니다.

예상: `추천 결과 조회 + X-Risk-Level: LOW 403`

### 5장 · 기록 — 왜 그렇게 판정했는지

> 지금까지의 판정이 허용까지 전부 한 줄씩 남았습니다. 신호 옆 괄호는 관측값/임계값이라, 기록만 보고도 판정을 재현하고 임계값을 조정할 수 있습니다. 토큰이나 요청 본문은 남기지 않습니다.

예상(일부, 관측값은 실행마다 다르다):

```
risk.audit user_id=42 method=GET path=/api/v1/recommend/... score=30 level=MEDIUM signals=[COST_PATH_SPIKE(10/10)] policy_version=v1 decision=THROTTLE degraded=false
risk.audit user_id=42 method=GET path=/api/v1/recommend/... score=85 level=HIGH signals=[FORBIDDEN_PATH_RETRY(3/3), COST_PATH_SPIKE(14/10), SENSITIVE_AFTER_FAIL] policy_version=v1 decision=BLOCK degraded=false
```

## 시간 창 주의

카운터는 첫 요청부터 고정 창(고비용 1분, 권한 거부 5분)으로 센다. 장 사이에 설명이 길어져 창이 끝나도 스크립트는 다시 10회째까지 불러 같은 결과를 만든다. 대신 3장에서 429 가 몇 번 먼저 보일 수 있다(권한 거부 30 + 조합 25 = 55, MEDIUM). 그때는 "창이 새로 열려 다시 쌓이는 중" 이라고 설명하면 된다.

## 주의 — 역할 A 의 오탐 조정 이후

2장은 지금 `GET /recommend/{jobId}` 조회도 고비용으로 세는 동작에 기대고 있다. 이 동작이 정상 사용자 오탐의 원인이라 A 에 조정을 요청해 두었다([normal-scenarios.md](normal-scenarios.md) N2).

- A 가 **조회를 고비용에서 빼면** 2장에서 429 가 나오지 않는다. 그때는 `COST_PATH` 를 접수 경로로 바꾸고 스크립트의 2·3장 호출을 `POST` 로 바꾼다. 접수는 실제 추천을 만들어 AI 쿼터를 쓰므로, 시연 계정·쿼터를 미리 확인한다.
- 조정 결과에 맞춰 이 대본과 스크립트를 갱신한다.

## 「인증 실패 반복」 장면을 넣지 않은 이유

기획서 9장 시나리오 2·3 은 "인증 실패 반복" 으로 위험을 만든다. 이 시연에서는 그 대신 "권한 거부 반복" 을 쓴다. 실제 스택에서 거절된 토큰이 세어지지 않는 경로가 있어서다.

- 거절된 토큰은 `RiskObservationInterceptor.afterCompletion` 에서 센다.
- 그런데 거절된 토큰으로 온 요청은 익명이 되어, 약관 검사 인터셉터(order 0)가 먼저 `INVALID_TOKEN` 예외로 멈춘다. 그러면 뒤 순서(order 1)인 관측 인터셉터의 `afterCompletion` 이 불리지 않는다. `USER_AUTH_ENFORCED=true` 면 Spring Security 가 401 을 돌려 인터셉터까지 오지도 않는다.
- 결과적으로 `AUTH_FAIL_BURST` 는 약관 검사를 건너뛰는 경로(초대 미리보기)에서만 세어진다. 감사 기록이 차단 판정에서 빠졌던 것(#11)과 같은 종류의 문제다.
- `RiskScenarioTest` 의 시나리오 2·3 은 카운터 값을 직접 넣어 만들어서 이 문제를 잡지 못한다([scenario-results.md](scenario-results.md) 「한계」).

역할 A 에 확인을 요청했다. 고치는 방법은 거절된 토큰 집계를 인터셉터가 아니라 서블릿 필터(JWT 필터 바로 뒤)로 옮기는 것이다.

## 초기화

카운터는 1~5분 뒤 저절로 사라진다. 리허설 직후 바로 다시 돌리려면 시연 계정의 카운터만 지운다(카운터는 Redis DB 3).

```bash
docker exec map-project-redis sh -c '
  [ -n "$REDIS_PASSWORD" ] && export REDISCLI_AUTH="$REDIS_PASSWORD"
  redis-cli -n 3 --scan --pattern "risk:*:<A 의 user_id>" | xargs -r redis-cli -n 3 DEL'
```

A 의 `user_id` 는 5장 기록의 `user_id=` 값이다.
