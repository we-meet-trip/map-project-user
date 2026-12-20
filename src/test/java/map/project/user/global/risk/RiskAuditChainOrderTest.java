package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 감사 기록이 실제 인터셉터 체인에서도 제한·차단 판정을 남기는지 확인한다.
 *
 * 기존 감사 테스트는 afterCompletion 을 직접 불러 체인을 거치지 않는다. 그래서
 * 집행이 preHandle 에서 false 를 돌려줄 때 그 뒤 순서의 인터셉터는 afterCompletion
 * 이 불리지 않는다는 Spring 동작을 잡지 못했다. 여기서는 각 설정 클래스의 ORDER
 * 값대로 인터셉터를 세워 요청을 실제로 흘려 본다.
 *
 * 평가(역할 A)는 카운터·엔진이 필요해 대역으로 바꾸고, 정해 둔 등급을 요청 속성에
 * 넣기만 한다. 집행(역할 B)과 기록(역할 C)은 실제 클래스를 쓴다.
 */
class RiskAuditChainOrderTest {

    private ch.qos.logback.classic.Logger logger;
    private ListAppender<ILoggingEvent> appender;
    private Level originalLevel;

    @BeforeEach
    void attachAppender() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        logger = context.getLogger(RiskAuditInterceptor.class);
        appender = new ListAppender<>();
        appender.setContext(context);
        appender.start();
        logger.addAppender(appender);
        originalLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(originalLevel);
    }

    @Test
    void 기록은_평가와_집행보다_앞_순서에_등록된다() {
        assertThat(RiskAuditConfiguration.ORDER)
                .isLessThan(RiskInterceptorConfiguration.ORDER)
                .isLessThan(RiskEnforcementConfiguration.ORDER);
    }

    @Test
    void 고비용_경로_HIGH_차단도_기록된다() throws Exception {
        mockMvc(RiskLevel.HIGH, false)
                .perform(post("/api/v1/recommend"))
                .andExpect(status().isForbidden());

        assertThat(recordedLine())
                .contains("decision=BLOCK")
                .contains("level=HIGH")
                .contains("user_id=42");
    }

    @Test
    void 고비용_경로_MEDIUM_제한도_기록된다() throws Exception {
        mockMvc(RiskLevel.MEDIUM, false)
                .perform(post("/api/v1/recommend"))
                .andExpect(status().isTooManyRequests());

        assertThat(recordedLine())
                .contains("decision=THROTTLE")
                .contains("level=MEDIUM");
    }

    @Test
    void 평가_불가로_고비용_경로를_막은_것도_기록된다() throws Exception {
        mockMvc(RiskLevel.LOW, true)
                .perform(post("/api/v1/recommend"))
                .andExpect(status().isForbidden());

        assertThat(recordedLine())
                .contains("decision=BLOCK")
                .contains("degraded=true");
    }

    @Test
    void 허용된_요청도_기록된다() throws Exception {
        mockMvc(RiskLevel.LOW, false)
                .perform(post("/api/v1/recommend"))
                .andExpect(status().isOk());

        assertThat(recordedLine()).contains("decision=ALLOW");
    }

    @Test
    void 평가_불가로_일반_조회를_통과시킨_것도_기록된다() throws Exception {
        mockMvc(RiskLevel.LOW, true)
                .perform(get("/api/v1/places"))
                .andExpect(status().isOk());

        assertThat(recordedLine())
                .contains("decision=ALLOW_WITH_WARN")
                .contains("degraded=true");
    }

    // ── request_id ─────────────────────────────────────────────────────────

    @Test
    void 차단된_요청에도_서버가_만든_request_id_가_남는다() throws Exception {
        mockMvc(RiskLevel.HIGH, false)
                .perform(post("/api/v1/recommend"))
                .andExpect(status().isForbidden());

        assertThat(recordedLine()).containsPattern(REQUEST_ID);
    }

    @Test
    void 요청자가_보낸_X_Request_Id_는_쓰지_않는다() throws Exception {
        mockMvc(RiskLevel.LOW, false)
                .perform(post("/api/v1/recommend").header("X-Request-Id", "attacker-chosen-id"))
                .andExpect(status().isOk());

        assertThat(recordedLine())
                .doesNotContain("attacker-chosen-id")
                .containsPattern(REQUEST_ID);
    }

    @Test
    void request_id_는_요청마다_다르다() throws Exception {
        MockMvc mvc = mockMvc(RiskLevel.LOW, false);
        mvc.perform(post("/api/v1/recommend")).andExpect(status().isOk());
        mvc.perform(post("/api/v1/recommend")).andExpect(status().isOk());

        assertThat(appender.list).hasSize(2);
        String first = requestIdOf(appender.list.get(0).getFormattedMessage());
        String second = requestIdOf(appender.list.get(1).getFormattedMessage());
        assertThat(first).isNotEqualTo(second);
    }

    // ── 헬퍼 ───────────────────────────────────────────────────────────────

    private static final java.util.regex.Pattern REQUEST_ID = java.util.regex.Pattern.compile(
            "request_id=[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    private static String requestIdOf(String line) {
        java.util.regex.Matcher m = REQUEST_ID.matcher(line);
        assertThat(m.find()).as(line).isTrue();
        return m.group();
    }

    /** 기록된 한 줄을 완성된 문장으로 돌려준다. */
    private String recordedLine() {
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0).getFormattedMessage();
    }

    /** 설정 클래스의 ORDER 값 순서대로 인터셉터를 세운 MockMvc. */
    private MockMvc mockMvc(RiskLevel level, boolean degraded) {
        RiskProperties properties = new RiskProperties();

        record Ordered(int order, HandlerInterceptor interceptor) {}
        List<Ordered> chain = new ArrayList<>(List.of(
                new Ordered(RiskAuditConfiguration.ORDER, new RiskAuditInterceptor(properties)),
                new Ordered(RiskInterceptorConfiguration.ORDER, new StubObservation(level, degraded)),
                new Ordered(RiskEnforcementConfiguration.ORDER, new RiskEnforcementInterceptor(
                        new PathClassifier(properties), new RiskEnforcementPolicy(), new ObjectMapper()))));
        chain.sort(Comparator.comparingInt(Ordered::order));

        return MockMvcBuilders.standaloneSetup(new DummyController())
                .addInterceptors(chain.stream().map(Ordered::interceptor).toArray(HandlerInterceptor[]::new))
                .build();
    }

    /** 역할 A 대역 — 정해 둔 평가 결과와 주체를 요청 속성에 넣는다. */
    private static final class StubObservation implements HandlerInterceptor {
        private final RiskLevel level;
        private final boolean degraded;

        StubObservation(RiskLevel level, boolean degraded) {
            this.level = level;
            this.degraded = degraded;
        }

        @Override
        public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
            request.setAttribute(RiskObservationInterceptor.SUBJECT_ATTR, 42L);
            request.setAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR,
                    new RiskAssessment(0, level, List.of(), List.of(), degraded, "v1-test", Instant.now()));
            return true;
        }
    }

    @RestController
    static class DummyController {
        @PostMapping("/api/v1/recommend")
        Map<String, String> recommend() {
            return Map.of("ok", "true");
        }

        @GetMapping("/api/v1/places")
        Map<String, String> places() {
            return Map.of("ok", "true");
        }
    }
}
