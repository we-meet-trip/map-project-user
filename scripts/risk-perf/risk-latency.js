// 위험 평가·집행·기록이 요청마다 더하는 지연을 잰다 (기획서 4-1 #6, 17-5 #5).
//
// 무엇을 때리는가: GET /api/v1/users/me
//   로그인한 사용자의 일반 조회 경로라 평가(A)·집행(B)·기록(C)이 모두 돈다.
//   한 계정으로 빠르게 부르면 REQUEST_RATE_SPIKE(15점)가 붙지만 LOW 에 머물러
//   언제나 ALLOW 로 끝난다. 그래서 429·403 이 섞이지 않고, 재는 것이 "판정을
//   거쳐 통과하는 요청" 의 비용이 된다.
//
// 고비용 경로(/recommend, /trip)를 때리지 않는 이유: 한 계정으로 10회만 불러도
//   THROTTLE 로 바뀌어 짧은 429 응답의 지연을 재게 되고, 모델 쿼터도 쓴다.
//
// 사용 (docs/risk/performance.md 의 절차를 따른다):
//   k6 run -e BASE_URL=http://127.0.0.1:8080 -e EMAIL=... -e PASSWORD=... \
//          -e LABEL=risk-on scripts/risk-perf/risk-latency.js
//
// 결과: 표준 출력 요약 + risk-perf-<LABEL>-<시각>.json (실행한 폴더) (p50·p95·p99·요청 수·상태 분포)

import http from 'k6/http';
import { check, fail } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = __ENV.BASE_URL || 'http://127.0.0.1:8080';
const LABEL = __ENV.LABEL || 'run';
const VUS = Number(__ENV.VUS || 10);
const WARMUP = __ENV.WARMUP || '20s';
const DURATION = __ENV.DURATION || '60s';
const TARGET = __ENV.TARGET || '/api/v1/users/me';

const nonOk = new Counter('non_200');

export const options = {
  scenarios: {
    // 예열 없이 재면 같은 조건이 두 배로 갈린다 (JIT·커넥션 풀·Redis 연결).
    warmup: {
      executor: 'constant-vus',
      vus: VUS,
      duration: WARMUP,
      tags: { phase: 'warmup' },
    },
    measure: {
      executor: 'constant-vus',
      vus: VUS,
      duration: DURATION,
      startTime: WARMUP,
      tags: { phase: 'measure' },
    },
  },
  // 요약에 측정 구간만 따로 나오게 하려고 거는 형식상의 기준이다. 실패시키지 않는다.
  thresholds: {
    'http_req_duration{phase:measure}': ['p(50)>=0', 'p(95)>=0', 'p(99)>=0'],
    'http_reqs{phase:measure}': ['count>=0'],
    'non_200{phase:measure}': ['count>=0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  if (!__ENV.EMAIL || !__ENV.PASSWORD) {
    fail('EMAIL, PASSWORD 환경변수로 테스트 계정을 넘겨야 한다');
  }
  const res = http.post(`${BASE_URL}/api/v1/auth/login`,
    JSON.stringify({ email: __ENV.EMAIL, password: __ENV.PASSWORD }),
    { headers: { 'Content-Type': 'application/json' } });
  if (res.status !== 200) {
    fail(`로그인 실패: ${res.status}`);
  }
  const token = res.json('accessToken');
  if (!token) {
    fail('응답에 accessToken 이 없다');
  }
  return { token };
}

export default function (data) {
  const res = http.get(`${BASE_URL}${TARGET}`, {
    headers: { Authorization: `Bearer ${data.token}` },
  });
  const ok = check(res, { '200': (r) => r.status === 200 });
  if (!ok) {
    nonOk.add(1);
  }
}

export function handleSummary(data) {
  const key = 'http_req_duration{phase:measure}';
  const d = data.metrics[key] ? data.metrics[key].values : {};
  const reqs = data.metrics['http_reqs{phase:measure}'];
  const bad = data.metrics['non_200{phase:measure}'];
  const result = {
    label: LABEL,
    target: TARGET,
    vus: VUS,
    warmup: WARMUP,
    duration: DURATION,
    p50_ms: d.med,
    p95_ms: d['p(95)'],
    p99_ms: d['p(99)'],
    avg_ms: d.avg,
    requests: reqs ? reqs.values.count : null,
    non_200: bad ? bad.values.count : 0,
    finished_at: new Date().toISOString(),
  };
  const stamp = result.finished_at.replace(/[:.]/g, '-');
  const line = `[${LABEL}] p50=${fmt(result.p50_ms)}ms p95=${fmt(result.p95_ms)}ms `
    + `p99=${fmt(result.p99_ms)}ms requests=${result.requests} non_200=${result.non_200}\n`;
  return {
    stdout: line,
    [`risk-perf-${LABEL}-${stamp}.json`]: JSON.stringify(result, null, 2),
  };
}

function fmt(v) {
  return typeof v === 'number' ? v.toFixed(2) : 'n/a';
}
