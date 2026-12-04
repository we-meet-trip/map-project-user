package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RiskEnforcementInterceptorTest {

    private final PathClassifier classifier = new PathClassifier(new RiskProperties());
    private final RiskEnforcementPolicy policy = new RiskEnforcementPolicy();
    private final RiskEnforcementInterceptor interceptor =
            new RiskEnforcementInterceptor(classifier, policy, new ObjectMapper());

    private MockHttpServletRequest request(String uri) {
        return new MockHttpServletRequest("POST", uri);
    }

    private RiskAssessment assessment(RiskLevel level, boolean degraded) {
        return new RiskAssessment(0, level, List.of(), List.of(), degraded, "test", Instant.now());
    }

    private void setAssessment(MockHttpServletRequest request, RiskAssessment assessment) {
        request.setAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR, assessment);
    }

    // ── 판정표 ─────────────────────────────────────────────────────────────

    @Test
    void COST_LOW_허용() throws Exception {
        MockHttpServletRequest req = request("/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.LOW, false));

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    @Test
    void COST_MEDIUM_제한() throws Exception {
        MockHttpServletRequest req = request("/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.MEDIUM, false));
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, res, null)).isFalse();
        assertThat(res.getStatus()).isEqualTo(429);
    }

    @Test
    void COST_HIGH_차단() throws Exception {
        MockHttpServletRequest req = request("/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.HIGH, false));
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, res, null)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
    }

    @Test
    void COST_degraded_차단() throws Exception {
        MockHttpServletRequest req = request("/api/v1/recommend");
        setAssessment(req, assessment(RiskLevel.LOW, true));
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, res, null)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
    }

    @Test
    void GENERAL_LOW_허용() throws Exception {
        MockHttpServletRequest req = request("/api/v1/places");
        setAssessment(req, assessment(RiskLevel.LOW, false));

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    @Test
    void GENERAL_MEDIUM_허용() throws Exception {
        MockHttpServletRequest req = request("/api/v1/places");
        setAssessment(req, assessment(RiskLevel.MEDIUM, false));

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    @Test
    void GENERAL_HIGH_제한() throws Exception {
        MockHttpServletRequest req = request("/api/v1/places");
        setAssessment(req, assessment(RiskLevel.HIGH, false));
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, res, null)).isFalse();
        assertThat(res.getStatus()).isEqualTo(429);
    }

    @Test
    void GENERAL_degraded_허용() throws Exception {
        MockHttpServletRequest req = request("/api/v1/places");
        setAssessment(req, assessment(RiskLevel.LOW, true));

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    // ── 특수 케이스 ────────────────────────────────────────────────────────

    @Test
    void 평가결과_없으면_통과() throws Exception {
        MockHttpServletRequest req = request("/api/v1/recommend");
        // 속성을 넣지 않음 — 비로그인·인증경로·기능꺼짐 상황과 동일

        assertThat(interceptor.preHandle(req, new MockHttpServletResponse(), null)).isTrue();
    }

    @Test
    void 헤더로_위험등급_위조해도_결과_안바뀜() throws Exception {
        // 공격자가 요청 헤더에 "나는 LOW 등급이에요" 를 써서 보내도
        // 인터셉터는 헤더가 아닌 요청 속성(서버 내부)만 읽으므로 판정에 영향 없음
        MockHttpServletRequest req = request("/api/v1/recommend");
        req.addHeader("X-Risk-Level", "LOW");
        setAssessment(req, assessment(RiskLevel.HIGH, false));
        MockHttpServletResponse res = new MockHttpServletResponse();

        assertThat(interceptor.preHandle(req, res, null)).isFalse();
        assertThat(res.getStatus()).isEqualTo(403);
    }
}
