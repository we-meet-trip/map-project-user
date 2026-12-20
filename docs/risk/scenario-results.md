# 검증 시나리오 6종 — 결과표

기획서 9장 · 13장 「테스트 시나리오 6종과 결과표」. 역할 C.

- 검증 코드: `src/test/java/map/project/user/global/risk/RiskScenarioTest.java`
- 실행: `./gradlew test --tests "map.project.user.global.risk.RiskScenarioTest"`
- 판: develop `9a48fb0` (PR #12 머지), 정책 `v1`
- CI: PR #12 의 [GitHub Actions 실행](https://github.com/we-meet-trip/map-project-user/actions/runs/50612475599) 성공 — `./gradlew clean test` 전체 통과

## 검증 방식

평가(A) `RiskObservationInterceptor` · 집행(B) `RiskEnforcementInterceptor` · 기록(C) `RiskAuditInterceptor` 를 **실제 클래스 그대로**, 설정의 ORDER 순서(-1 → 1 → 2)대로 세우고 MockMvc 로 요청을 흘린다. 응답 상태와 `risk.audit` 기록 내용을 함께 확인한다.

바꾼 것은 둘뿐이다.

- Redis 카운터 → 메모리 카운터. 요청마다 올리고, 없는 키는 0 으로 읽고, 장애 스위치를 켜면 읽기·쓰기가 실패한다. 시간 창은 흉내 내지 않는다(각 시나리오가 창 안에서 끝난다고 본다).
- 대상 컨트롤러 → 모든 `/api/v1/**` 에 200 을 주는 대역. 판정은 컨트롤러 앞에서 끝나므로 결과에 영향이 없다.

## 결과

| # | 시나리오 | 입력 | 기대 결과 (9장) | 실제 응답 | 실제 기록 | 결과 |
|---|---|---|---|---|---|---|
| 1 | 평범한 사용자 흐름 | 장소 검색 → 날씨 → 추천 접수 → 결과 조회 3회 → 일정 저장 → 일정 열기 (8요청) | 전부 허용, ALLOW 기록 | 8건 모두 200 | 8줄 모두 `level=LOW decision=ALLOW` | ✅ 통과 |
| 2 | 인증 실패 반복 후 일반 조회 | 거절된 토큰 5회 뒤 `GET /places/search` | 허용 또는 제한 — 자원 민감도에 따라 | 200 | `level=MEDIUM signals=[AUTH_FAIL_BURST(5/5)] decision=ALLOW` | ✅ 통과 (일반 조회라 MEDIUM 에서 허용) |
| 3 | 인증 실패 반복 후 고비용 경로 | 거절된 토큰 5회 뒤 `POST /recommend` | 제한 또는 차단, `SENSITIVE_AFTER_FAIL` 기록 | 403 | `score=60 level=HIGH signals=[AUTH_FAIL_BURST(5/5), SENSITIVE_AFTER_FAIL] decision=BLOCK` | ✅ 통과 |
| 4-a | 위험 헤더 주입 — 위험한 사용자가 "안전" 주장 | 3번 상태 + `X-Risk-Level: LOW`, `X-Risk-Score: 0`, `X-Risk-Decision: ALLOW`, `X-Risk-Assessment` | 헤더 무시, 서버 계산으로 판정 | 403 | `level=HIGH decision=BLOCK` | ✅ 통과 |
| 4-b | 위험 헤더 주입 — 정상 사용자가 "위험" 주장 | 깨끗한 상태 + `X-Risk-Level: HIGH` 등 | 헤더 무시, 서버 계산으로 판정 | 200 | `level=LOW decision=ALLOW` | ✅ 통과 |
| 5 | 관문을 우회한 직접 호출 | 3번 상태 + 관문이 아닌 주소(203.0.113.7)에서 직접, `X-Forwarded-For`·`X-Real-IP` 위조 | 서버측 집행이라 동일하게 판정 | 403 | `level=HIGH decision=BLOCK` | ✅ 통과 |
| 6-a | 엔진 실패 — 고비용 경로 | 카운터 저장소 장애 상태에서 `POST /recommend` | 민감 API 는 열리지 않는다 | 403 | `signals=[EVAL_UNAVAILABLE] decision=BLOCK degraded=true` | ✅ 통과 |
| 6-b | 엔진 실패 — 일반 조회 | 카운터 저장소 장애 상태에서 `GET /places/search` | 통과하며 경고를 남긴다 | 200 | `decision=ALLOW_WITH_WARN degraded=true` | ✅ 통과 |

**6종 8케이스 모두 기대 결과와 일치한다.**

4번과 5번이 「서버측 집행」을, 6번이 10장의 「실패 시 안전」 설계를 증명한다. 모든 케이스에서 제한·차단까지 `risk.audit` 한 줄이 남아 판정 기록률 100% 를 함께 확인한다(감사 순서 수정 PR #11 이후).

## 성공 기준 대비 (기획서 0장)

| 기준 | 결과 | 근거 |
|---|---|---|
| 테스트 대상 위험 조합 차단율 100% | 충족 | 3, 4-a, 5, 6-a 모두 차단 |
| 정상 시나리오 오탐 0건 | **미충족** | 정상 시나리오 N2(추천 결과 폴링)에서 약 27초 뒤 THROTTLE. 아래 참고 |
| 판정 기록률 100% | 충족 | 8케이스 모두 기록, 제한·차단 포함 |

## 알려진 오탐 — 정상 시나리오 N2

추천 결과 조회(`GET /recommend/{jobId}`)가 고비용 카운터에 들어가, 3초 간격 폴링으로 접수 후 10번째 요청(약 27초)에 `COST_PATH_SPIKE(10/10)` → MEDIUM → THROTTLE(429) 가 된다.

- 재현 테스트: `RiskScenarioTest.오탐_재현_추천_결과를_3초마다_조회하면_10번째_요청부터_제한된다` — CI 에서 통과(= 오탐이 실제로 난다)
- 상세와 조정 후보: [normal-scenarios.md](normal-scenarios.md)
- 상태: 역할 A 에 임계값·경로 분류 조정 요청함. 조정이 머지되면 재현 테스트의 기대값을 "허용" 으로 뒤집고 이 표를 갱신한다.

## 한계

- 단위·통합 수준 검증이다. 실제 Redis 의 시간 창, 관문(nginx)의 실IP 복원, 실제 JWT 필터는 거치지 않는다. 시나리오 5 는 "판정이 IP 에 기대지 않는다" 를 보이는 것이고, 관문 설정 자체의 검증은 아니다.
- 시나리오 2·3 의 인증 실패는 카운터 값을 직접 넣어 만든다. 거절된 토큰을 실제로 세는 동작은 `RiskObservationInterceptorTest` 가 따로 확인한다.
- 실제 스택에서의 확인(로그 수집 · 성능 측정)은 [performance.md](performance.md) 와 [normal-scenarios.md](normal-scenarios.md) 의 절차로 따로 한다.

## 실제 스택 로그 분석

정상 흐름을 돌려 모은 `risk.audit` 로그는 아래 스크립트로 오탐 후보와 신호별 임계 여유를 뽑는다.

```bash
python3 scripts/risk/analyze_audit.py audit.log > audit-report.md
```

결과의 「2. 제한·차단된 요청」 이 오탐 후보, 「3. 신호별 관측값 / 임계값」 이 임계값 조정 근거다.
