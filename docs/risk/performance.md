# 위험 기반 접근 제어 — 성능 비교 (집행 전후)

기획서 4-1 #6, 17-5 #5. 평가(A)·집행(B)·기록(C)이 요청마다 더하는 지연을, 기능을 켰을 때와 껐을 때의 **차이값**으로 잰다. 목표는 추가 지연 p95 5ms 이하다. 넘으면 원인을 분석해 결과와 함께 보고한다.

## 무엇을 재는가

- 대상: `GET /api/v1/users/me`. 로그인한 사용자의 일반 조회 경로라 세 인터셉터가 모두 돈다.
- 한 계정으로 빠르게 불러도 `REQUEST_RATE_SPIKE`(15점)만 붙어 LOW 에 머물고, 늘 ALLOW 로 끝난다. 그래서 429·403 이 섞이지 않는다. 결과의 `non_200` 이 0 인지 꼭 본다.
- 고비용 경로는 재지 않는다. 10회만 불러도 THROTTLE 이 되어 짧은 429 응답을 재게 되고, 모델 쿼터도 쓴다.
- 기준선: A 가 평가만 켠 상태(집행·기록 없음)로 잰 값 — 중앙값 +0.72ms, p95 +1.15ms.

## 준비

1. [map-project-infra](https://github.com/we-meet-trip/map-project-infra) 의 빠른 시작대로 전체 스택을 띄운다. user 는 develop 최신(#11 감사 순서 수정 포함)으로 빌드한다.
2. k6 를 설치한다 (`brew install k6` 또는 https://grafana.com/docs/k6/latest/set-up/install-k6/).
3. 테스트 계정 하나를 만든다 (`POST /api/v1/auth/signup`). 약관 동의가 필요하면 앱이나 `POST /api/v1/consents/...` 로 먼저 끝낸다.
4. **켜고 끄는 스위치를 컨테이너에 넘긴다.** infra 의 `docker-compose.yml` 은 `USER_RISK_ENABLED` 를 user 컨테이너에 넘기지 않는다. infra 폴더에 아래 파일을 만든다 (커밋하지 않는다).

   ```yaml
   # map-project-infra/docker-compose.override.yml
   services:
     user:
       environment:
         USER_RISK_ENABLED: ${USER_RISK_ENABLED:-true}
   ```

## 절차

같은 기계에서, 다른 무거운 작업 없이 돌린다. 켠 상태와 끈 상태를 **번갈아 두 번 이상** 잰다 (켬 → 끔 → 켬 → 끔). 측정 기계 쪽 요인은 두 조건에서 같이 상쇄되므로 절대값이 아니라 차이값으로 읽는다.

```bash
cd map-project-infra

# 1) 켬
USER_RISK_ENABLED=true docker compose up -d user
docker compose exec user printenv USER_RISK_ENABLED   # true 인지 확인
k6 run -e EMAIL=... -e PASSWORD=... -e LABEL=on-1 ../map-project-user/scripts/risk-perf/risk-latency.js

# 2) 끔
USER_RISK_ENABLED=false docker compose up -d user
docker compose exec user printenv USER_RISK_ENABLED   # false 인지 확인
k6 run -e EMAIL=... -e PASSWORD=... -e LABEL=off-1 ../map-project-user/scripts/risk-perf/risk-latency.js

# 3) 다시 켬 → 4) 다시 끔 (LABEL=on-2, off-2)
```

- 스크립트는 20초 예열 뒤 60초를 잰다. 예열 구간은 결과에 넣지 않는다.
- 동시 사용자 수는 `-e VUS=10` (기본값), 시간은 `-e WARMUP=20s -e DURATION=60s` 로 바꾼다. 네 번 모두 같은 값으로 돌린다.
- 결과는 화면 한 줄과 `risk-perf-<LABEL>-<시각>.json` 파일로 남는다.
- 켠 상태에서는 user 로그에 `risk.audit` 줄이 요청마다 하나씩 생기는지도 본다 (`docker logs map-project-user 2>&1 | grep -c risk.audit`). 기록률 100% 의 근거가 된다.

## 결과표

| 회차 | 조건 | 요청 수 | non_200 | p50 (ms) | p95 (ms) | p99 (ms) |
|---|---|---|---|---|---|---|
| 1 | 켬 | | | | | |
| 1 | 끔 | | | | | |
| 2 | 켬 | | | | | |
| 2 | 끔 | | | | | |

| | 중앙값 차이 | p95 차이 | 목표 (p95 ≤ 5ms) |
|---|---|---|---|
| 1회차 (켬 − 끔) | | | |
| 2회차 (켬 − 끔) | | | |
| **평균** | | | |
| A 기준선 (평가만) | +0.72ms | +1.15ms | 충족 |

측정 환경: 기계 ___, CPU ___, 메모리 ___, VUS ___, 측정 시각 ___

## 읽는 법

- A 기준선과 비교하면 집행(B)과 기록(C)이 더한 몫이 보인다. 기록은 요청마다 로그 한 줄이라 차이가 작아야 정상이다.
- 두 회차의 차이값이 크게 다르면 측정이 흔들린 것이다. 한 번 더 번갈아 잰다.
- p95 차이가 5ms 를 넘으면 원인을 찾는다. 후보는 Redis 왕복(카운터 증가 + 일괄 읽기, 요청당 2회), 로그 출력 동기 쓰기, 응답 JSON 직렬화(차단 시에만)다.
