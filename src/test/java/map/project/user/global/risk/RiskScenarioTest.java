package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 기획서 9장 검증 시나리오 6종 — 역할 C
 *
 * 평가(A)·집행(B)·기록(C) 세 인터셉터를 실제 클래스 그대로, 설정의 ORDER 순서대로
 * 세우고 요청을 흘려 9장 표의 기대 결과와 맞는지 확인한다. 바꾼 것은 둘뿐이다.
 *
 * - Redis 카운터: 메모리 카운터로 바꿨다. 실제와 같이 요청마다 올리고, 없는 키는
 *   0 으로 읽고, "저장소 장애" 스위치를 켜면 읽기·쓰기가 모두 실패한다.
 *   시간 창(1분·5분)은 흉내 내지 않는다 — 각 시나리오가 창 안에서 끝난다고 본다.
 * - 대상 컨트롤러: 모든 /api/v1/** 에 200 을 주는 대역. 판정은 컨트롤러 앞에서
 *   끝나므로 실제 컨트롤러가 무엇을 하는지는 결과에 영향이 없다.
 *
 * 임계값·점수는 RiskProperties 기본값(policy v1)을 쓴다. 기본값이 바뀌면 이 표도
 * 같이 바뀌어야 한다.
 */
class RiskScenarioTest {

    private static final Long USER = 42L;

    private final RiskProperties properties = new RiskProperties();
    private final RiskCounters counters = mock(RiskCounters.class);
    private final RiskSubjectResolver subjectResolver = mock(RiskSubjectResolver.class);

    /** 메모리 카운터. 열쇠 → 값. */
    private final Map<String, Long> store = new HashMap<>();
    /** true 면 저장소에 닿지 못하는 상황. */
    private boolean storeDown = false;

    private MockMvc mockMvc;

    private ch.qos.logback.classic.Logger auditLogger;
    private ListAppender<ILoggingEvent> appender;
    private Level originalLevel;

    @BeforeEach
    void setUp() {
        when(counters.increment(any(), any())).thenAnswer(call -> {
            if (storeDown) {
                return Optional.empty();
            }
            String key = call.getArgument(0);
            return Optional.of(store.merge(key, 1L, Long::sum));
        });
        when(counters.readAll(anyList())).thenAnswer(call -> {
            if (storeDown) {
                return Optional.empty();
            }
            List<String> keys = call.getArgument(0);
            Map<String, Long> result = new LinkedHashMap<>();
            for (String key : keys) {
                result.put(key, store.getOrDefault(key, 0L));
            }
            return Optional.of(result);
        });

        mockMvc = buildChain();

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(USER, null, List.of()));

        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        auditLogger = context.getLogger(RiskAuditInterceptor.class);
        appender = new ListAppender<>();
        appender.setContext(context);
        appender.start();
        auditLogger.addAppender(appender);
        originalLevel = auditLogger.getLevel();
        auditLogger.setLevel(Level.INFO);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        auditLogger.detachAppender(appender);
        appender.stop();
        auditLogger.setLevel(originalLevel);
    }

    // ── 시나리오 1 — 평범한 사용자 흐름 ─────────────────────────────────────
    // 기대: 전부 허용, ALLOW 기록. (지연 증가량은 k6 로 따로 잰다)

    @Test
    void 시나리오1_평범한_사용자_흐름은_전부_허용되고_ALLOW_로_기록된다() throws Exception {
        // 앱을 열고 → 장소·날씨를 보고 → 추천을 받아 → 결과를 3번 조회하고 → 일정을 저장해 연다.
        List<MockHttpServletRequestBuilder> flow = List.of(
                get("/api/v1/places/search"),
                get("/api/v1/weather/forecast"),
                post("/api/v1/recommend"),
                get("/api/v1/recommend/job-1"),
                get("/api/v1/recommend/job-1"),
                get("/api/v1/recommend/job-1"),
                post("/api/v1/schedules"),
                get("/api/v1/schedules/1"));

        for (MockHttpServletRequestBuilder request : flow) {
            mockMvc.perform(request).andExpect(status().isOk());
        }

        assertThat(auditLines()).hasSize(flow.size())
                .allSatisfy(line -> assertThat(line)
                        .contains("decision=ALLOW ")
                        .contains("level=LOW"));
    }

    // ── 시나리오 2 — 인증 실패 반복 후 일반 조회 ─────────────────────────────
    // 기대: 자원 민감도에 따라 갈린다. 일반 조회는 MEDIUM 에서 허용.

    @Test
    void 시나리오2_인증_실패_반복_후_일반_조회는_MEDIUM_이지만_허용된다() throws Exception {
        authFailures(5);

        mockMvc.perform(get("/api/v1/places/search")).andExpect(status().isOk());

        assertThat(lastAuditLine())
                .contains("level=MEDIUM")
                .contains("AUTH_FAIL_BURST(5/5)")
                .contains("decision=ALLOW ");
    }

    // ── 시나리오 3 — 인증 실패 반복 후 고비용 경로 ───────────────────────────
    // 기대: 제한 또는 차단, SENSITIVE_AFTER_FAIL 기록.

    @Test
    void 시나리오3_인증_실패_반복_후_고비용_경로는_차단되고_SENSITIVE_AFTER_FAIL_이_남는다() throws Exception {
        authFailures(5);

        mockMvc.perform(post("/api/v1/recommend")).andExpect(status().isForbidden());

        // AUTH_FAIL_BURST 35 + SENSITIVE_AFTER_FAIL 25 = 60 → HIGH
        assertThat(lastAuditLine())
                .contains("score=60")
                .contains("level=HIGH")
                .contains("SENSITIVE_AFTER_FAIL")
                .contains("decision=BLOCK");
    }

    // ── 시나리오 4 — 위험 상태 헤더를 직접 주입 ──────────────────────────────
    // 기대: 헤더를 무시하고 서버 계산 결과로 판정.

    @Test
    void 시나리오4_위험한_사용자가_안전하다는_헤더를_넣어도_차단된다() throws Exception {
        authFailures(5);

        mockMvc.perform(withRiskHeaders(post("/api/v1/recommend"), "LOW", "0", "ALLOW"))
                .andExpect(status().isForbidden());

        assertThat(lastAuditLine()).contains("level=HIGH").contains("decision=BLOCK");
    }

    @Test
    void 시나리오4_정상_사용자가_위험하다는_헤더를_넣어도_허용된다() throws Exception {
        mockMvc.perform(withRiskHeaders(post("/api/v1/recommend"), "HIGH", "100", "BLOCK"))
                .andExpect(status().isOk());

        assertThat(lastAuditLine()).contains("level=LOW").contains("decision=ALLOW ");
    }

    // ── 시나리오 5 — 관문을 우회한 직접 호출 ─────────────────────────────────
    // 기대: 집행 지점이 서버측이므로 관문을 거쳤을 때와 동일하게 판정.

    @Test
    void 시나리오5_관문을_거치지_않은_직접_호출도_같은_판정을_받는다() throws Exception {
        authFailures(5);

        // 관문이 붙이는 헤더 없이, 관문이 아닌 주소에서 바로 온 요청.
        // 출발지를 속이는 헤더를 직접 붙여도 판정은 주체(user_id) 기준이라 달라지지 않는다.
        mockMvc.perform(post("/api/v1/recommend")
                        .with(request -> {
                            request.setRemoteAddr("203.0.113.7");
                            return request;
                        })
                        .header("X-Forwarded-For", "10.0.0.1")
                        .header("X-Real-IP", "127.0.0.1"))
                .andExpect(status().isForbidden());

        assertThat(lastAuditLine()).contains("level=HIGH").contains("decision=BLOCK");
    }

    // ── 시나리오 6 — 엔진 자체가 실패 ────────────────────────────────────────
    // 기대: 민감 API 는 열리지 않고, 일반 조회는 통과하며 경고를 남긴다.

    @Test
    void 시나리오6_평가_불가면_고비용_경로는_막힌다() throws Exception {
        storeDown = true;

        mockMvc.perform(post("/api/v1/recommend")).andExpect(status().isForbidden());

        assertThat(lastAuditLine())
                .contains("degraded=true")
                .contains("EVAL_UNAVAILABLE")
                .contains("decision=BLOCK");
    }

    @Test
    void 시나리오6_평가_불가여도_일반_조회는_통과하고_경고로_기록된다() throws Exception {
        storeDown = true;

        mockMvc.perform(get("/api/v1/places/search")).andExpect(status().isOk());

        assertThat(lastAuditLine())
                .contains("degraded=true")
                .contains("decision=ALLOW_WITH_WARN");
    }

    // ── 오탐 재현 — 정상 시나리오 N2 (docs/risk/normal-scenarios.md) ─────────
    //
    // 추천 결과는 비동기다. 앱은 POST /recommend 로 접수한 뒤 GET /recommend/{jobId}
    // 를 Retry-After: 3 에 맞춰 3초마다 조회한다(docs/architecture.md). 조회도
    // /api/v1/recommend 아래라 고비용 카운터를 올리므로, 추천 하나가 27초를 넘기면
    // 1분 창 안에서 10회에 닿아 COST_PATH_SPIKE(30점, MEDIUM) → THROTTLE 이 된다.
    // agent 시간 상한은 60초라 정상 사용자가 충분히 겪을 수 있다.
    //
    // 이 테스트는 지금 정책(v1)의 동작을 그대로 붙잡아 둔 재현이다. 임계값이나 경로
    // 분류를 고쳐 오탐을 없애면 이 테스트는 실패한다 — 그때 기대값을 "전부 허용" 으로
    // 뒤집고 이 주석을 조정 내역과 함께 고친다.

    @Test
    void 추천_결과를_3초마다_조회해도_제한되지_않는다() throws Exception {
        // 역할 C 가 찾은 오탐을 고친 뒤의 기대값이다. 접수(POST)만 고비용으로
        // 세므로, Retry-After 에 맞춘 조회(GET)는 쿼터를 깎지 않는다.
        mockMvc.perform(post("/api/v1/recommend")).andExpect(status().isOk());

        // agent 상한 60초 동안 3초 간격이면 20회. 예전에는 9번째에서 걸렸다.
        for (int poll = 1; poll <= 20; poll++) {
            mockMvc.perform(get("/api/v1/recommend/job-1")).andExpect(status().isOk());
        }

        assertThat(lastAuditLine())
                .contains("decision=ALLOW")
                .doesNotContain("COST_PATH_SPIKE");
    }

    @Test
    void 추천_접수를_연달아_열번_하면_고비용_신호가_걸린다() throws Exception {
        // 조회를 뺀 대신 접수 자체는 그대로 잡히는지 확인한다. 쿼터를 소진시키는
        // 공격은 접수에서 일어나므로 여기가 막히면 탐지 능력이 줄어든 것이다.
        for (int submit = 1; submit <= 9; submit++) {
            mockMvc.perform(post("/api/v1/recommend")).andExpect(status().isOk());
        }

        mockMvc.perform(post("/api/v1/recommend")).andExpect(status().isTooManyRequests());

        assertThat(lastAuditLine())
                .contains("COST_PATH_SPIKE(10/10)")
                .contains("level=MEDIUM")
                .contains("decision=THROTTLE");
    }

    // ── 헬퍼 ───────────────────────────────────────────────────────────────

    /** 설정 클래스의 ORDER 값 순서대로 평가·집행·기록을 세운다. */
    private MockMvc buildChain() {
        PathClassifier classifier = new PathClassifier(properties);
        RiskEngine engine = new RiskEngine(properties, counters);

        record Ordered(int order, HandlerInterceptor interceptor) {}
        List<Ordered> chain = new ArrayList<>(List.of(
                new Ordered(RiskAuditConfiguration.ORDER,
                        new RiskAuditInterceptor(properties)),
                new Ordered(RiskInterceptorConfiguration.ORDER,
                        new RiskObservationInterceptor(properties, classifier, counters, engine)),
                new Ordered(RiskEnforcementConfiguration.ORDER,
                        new RiskEnforcementInterceptor(classifier, new RiskEnforcementPolicy(), new ObjectMapper()))));
        chain.sort(Comparator.comparingInt(Ordered::order));

        return MockMvcBuilders.standaloneSetup(new AnyApiController())
                .addInterceptors(chain.stream().map(Ordered::interceptor).toArray(HandlerInterceptor[]::new))
                .build();
    }

    /** 최근 5분 안에 거절된 토큰이 n 번 있었던 주체로 만든다. */
    private void authFailures(long n) {
        store.put(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, USER), n);
    }

    /** 요청자가 위험 상태를 직접 주장하는 헤더. 서버는 이것들을 읽지 않아야 한다. */
    private static MockHttpServletRequestBuilder withRiskHeaders(
            MockHttpServletRequestBuilder request, String level, String score, String decision) {
        return request
                .header("X-Risk-Level", level)
                .header("X-Risk-Score", score)
                .header("X-Risk-Decision", decision)
                .header("X-Risk-Assessment", "{\"level\":\"" + level + "\"}");
    }

    private List<String> auditLines() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    private String lastAuditLine() {
        List<String> lines = auditLines();
        assertThat(lines).isNotEmpty();
        return lines.get(lines.size() - 1);
    }

    /** 모든 /api/v1/** 에 200 을 주는 대역 컨트롤러. */
    @RestController
    static class AnyApiController {
        @RequestMapping("/api/v1/**")
        Map<String, String> any() {
            return Map.of("ok", "true");
        }
    }
}
