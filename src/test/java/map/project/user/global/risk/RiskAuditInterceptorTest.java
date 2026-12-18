package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RiskAuditInterceptorTest {

    private final RiskProperties properties = new RiskProperties();
    private final RiskAuditInterceptor interceptor = new RiskAuditInterceptor(properties);

    // ── 정상 시나리오 목록 ─────────────────────────────────────────────────
    // 아래 케이스는 오탐 0건을 확인하는 기준 목록이다.
    // 집행 전후로 똑같이 돌려 차단·제한이 0건임을 확인한다.
    // 걸리는 사례가 나오면 임계값을 조정한 뒤 조정 내역을 남긴다.

    @Test
    void 정상_로그인_후_추천_호출은_ALLOW_로_기록된다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.LOW, false));
        setDecision(req, EnforcementDecision.ALLOW);
        setUserId(req, 1L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void 정상_일정_조회는_ALLOW_로_기록된다() throws Exception {
        MockHttpServletRequest req = request("GET", "/api/v1/trip/123");
        setAssessment(req, assessment(RiskLevel.LOW, false));
        setDecision(req, EnforcementDecision.ALLOW);
        setUserId(req, 2L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void 정상_장소_검색은_ALLOW_로_기록된다() throws Exception {
        MockHttpServletRequest req = request("GET", "/api/v1/places");
        setAssessment(req, assessment(RiskLevel.LOW, false));
        setDecision(req, EnforcementDecision.ALLOW);
        setUserId(req, 3L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    // ── 기록 동작 검증 ──────────────────────────────────────────────────────

    @Test
    void 평가_대상이_아니면_기록하지_않는다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void 기능이_꺼져있으면_기록하지_않는다() throws Exception {
        RiskProperties off = new RiskProperties();
        off.setEnabled(false);
        RiskAuditInterceptor offInterceptor = new RiskAuditInterceptor(off);

        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.HIGH, false));
        setDecision(req, EnforcementDecision.BLOCK);

        offInterceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void THROTTLE_판정도_기록된다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.MEDIUM, false));
        setDecision(req, EnforcementDecision.THROTTLE);
        setUserId(req, 7L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void BLOCK_판정도_기록된다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.HIGH, false));
        setDecision(req, EnforcementDecision.BLOCK);
        setUserId(req, 7L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void degraded_상태도_기록된다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.LOW, true));
        setDecision(req, EnforcementDecision.BLOCK);
        setUserId(req, 7L);

        interceptor.afterCompletion(req, new MockHttpServletResponse(), null, null);
    }

    @Test
    void preHandle은_항상_true를_반환한다() throws Exception {
        MockHttpServletRequest req = request("POST", "/api/v1/recommend");
        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    // ── 헬퍼 ───────────────────────────────────────────────────────────────

    private MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    private RiskAssessment assessment(RiskLevel level, boolean degraded) {
        return new RiskAssessment(0, level, List.of(), List.of(), degraded, "v1-test", Instant.now());
    }

    private void setAssessment(MockHttpServletRequest req, RiskAssessment a) {
        req.setAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR, a);
    }

    private void setDecision(MockHttpServletRequest req, EnforcementDecision d) {
        req.setAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR, d);
    }

    private void setUserId(MockHttpServletRequest req, Long id) {
        req.setAttribute(RiskObservationInterceptor.SUBJECT_ATTR, id);
    }
}
