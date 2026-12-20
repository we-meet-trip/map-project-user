package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.security.JwtAuthenticationFilter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

class RiskObservationInterceptorTest {

    private static final Long USER = 7L;

    private final RiskProperties properties = new RiskProperties();
    private final RiskCounters counters = mock(RiskCounters.class);
    private final RiskSubjectResolver subjectResolver = mock(RiskSubjectResolver.class);
    private final PathClassifier classifier = new PathClassifier(properties);
    private final RiskEngine engine = new RiskEngine(properties, counters);

    private final List<String> incremented = new ArrayList<>();
    private final List<String> decremented = new ArrayList<>();

    private final RiskObservationInterceptor interceptor =
            new RiskObservationInterceptor(properties, classifier, counters, engine);

    {
        when(counters.readAll(anyList())).thenReturn(Optional.of(java.util.Map.of()));
        when(counters.increment(any(), any())).thenAnswer(call -> {
            incremented.add(call.getArgument(0));
            return Optional.of(1L);
        });
        when(counters.decrement(any())).thenAnswer(call -> {
            decremented.add(call.getArgument(0));
            return Optional.of(0L);
        });
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void login() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(USER, null, List.of()));
    }

    private MockHttpServletRequest request(String method, String uri) {
        return new MockHttpServletRequest(method, uri);
    }

    @Test
    void 절대로_요청을_막지_않는다() throws Exception {
        // 역할 경계를 코드로 지킨다 — 어떤 상황에서도 preHandle 은 true 를 돌려준다.
        login();
        for (String uri : new String[]{"/api/v1/recommend", "/api/v1/places", "/api/v1/auth/login"}) {
            assertThat(interceptor.preHandle(request("POST", uri), new MockHttpServletResponse(), null))
                    .as(uri)
                    .isTrue();
        }
        SecurityContextHolder.clearContext();
        assertThat(interceptor.preHandle(request("POST", "/api/v1/recommend"),
                new MockHttpServletResponse(), null)).isTrue();
    }

    @Test
    void 평가_결과를_요청_속성에_남긴다() throws Exception {
        login();
        MockHttpServletRequest request = request("POST", "/api/v1/recommend");

        interceptor.preHandle(request, new MockHttpServletResponse(), null);

        assertThat(request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR))
                .isInstanceOf(RiskAssessment.class);
    }

    @Test
    void 비로그인_요청은_평가하지도_세지도_않는다() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/v1/recommend");

        interceptor.preHandle(request, new MockHttpServletResponse(), null);

        assertThat(request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR)).isNull();
        assertThat(incremented).isEmpty();
    }

    @Test
    void 인증_경로는_세지_않는다() throws Exception {
        // 기존 RateLimitFilter 담당 구간이라 여기서 또 세면 같은 사건을 두 번 센다.
        login();
        MockHttpServletRequest request = request("POST", "/api/v1/auth/login");

        interceptor.preHandle(request, new MockHttpServletResponse(), null);

        assertThat(incremented).isEmpty();
        assertThat(request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR)).isNull();
    }

    @Test
    void 고비용_요청은_고비용_카운터만_올린다() throws Exception {
        login();

        interceptor.preHandle(request("POST", "/api/v1/recommend"), new MockHttpServletResponse(), null);

        assertThat(incremented).containsExactly(RiskCounters.key(RiskEngine.COUNTER_COST, USER));
    }

    @Test
    void 일반_요청은_일반_카운터만_올린다() throws Exception {
        login();

        interceptor.preHandle(request("GET", "/api/v1/places"), new MockHttpServletResponse(), null);

        assertThat(incremented).containsExactly(RiskCounters.key(RiskEngine.COUNTER_REQUEST, USER));
    }

    @Test
    void OPTIONS_는_건너뛴다() throws Exception {
        login();

        interceptor.preHandle(request("OPTIONS", "/api/v1/recommend"), new MockHttpServletResponse(), null);

        assertThat(incremented).isEmpty();
    }

    @Test
    void 꺼두면_아무것도_하지_않는다() throws Exception {
        properties.setEnabled(false);
        login();
        MockHttpServletRequest request = request("POST", "/api/v1/recommend");

        interceptor.preHandle(request, new MockHttpServletResponse(), null);
        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        assertThat(incremented).isEmpty();
        assertThat(request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR)).isNull();
    }

    @Test
    void 권한_거부_응답이면_거부_카운터를_올린다() throws Exception {
        login();
        MockHttpServletRequest request = request("GET", "/api/v1/places");
        interceptor.preHandle(request, new MockHttpServletResponse(), null);
        incremented.clear();

        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(403);
        interceptor.afterCompletion(request, response, null, null);

        assertThat(incremented).containsExactly(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER));
    }

    @Test
    void 정상_응답이면_거부_카운터를_올리지_않는다() throws Exception {
        login();
        MockHttpServletRequest request = request("GET", "/api/v1/places");
        interceptor.preHandle(request, new MockHttpServletResponse(), null);
        incremented.clear();

        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(200);
        interceptor.afterCompletion(request, response, null, null);

        assertThat(incremented).isEmpty();
    }

    @Test
    void 위조된_토큰은_주체를_믿을_수_없어_세지_않는다() {
        // 서명이 깨진 토큰의 주체로 카운터 열쇠를 만들면, 남의 식별자를 적어 보내
        // 그 사람의 점수를 올릴 수 있다.
        MockHttpServletRequest request = request("GET", "/api/v1/places");
        request.setAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR, ErrorCode.INVALID_TOKEN);

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        assertThat(incremented).isEmpty();
        verify(subjectResolver, never()).resolve(any());
    }

    @Test
    void 관찰_구간이_설정값_그대로_카운터_수명이_된다() throws Exception {
        login();

        interceptor.preHandle(request("POST", "/api/v1/recommend"), new MockHttpServletResponse(), null);

        verify(counters).increment(RiskCounters.key(RiskEngine.COUNTER_COST, USER),
                Duration.ofSeconds(properties.getCostPathSpike().getWindowSeconds()));
    }

    // ── 차단이 신호를 만드는 되먹임 ─────────────────────────────────────

    @Test
    void 위험_차단이_낸_403_은_권한거부_신호로_세지_않는다() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/recommend");
        request.setAttribute(RiskObservationInterceptor.SUBJECT_ATTR, USER);
        request.setAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR, EnforcementDecision.BLOCK);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(403);

        interceptor.afterCompletion(request, response, null, null);

        // 차단된 사용자가 재시도할 때마다 신호가 붙으면, 재시도만으로 창이 계속
        // 늘어나 스스로 풀려날 수 없게 된다.
        assertThat(incremented).doesNotContain(
                RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER));
    }

    @Test
    void 진짜_권한_거부_403_은_그대로_센다() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/v1/admin/users");
        request.setAttribute(RiskObservationInterceptor.SUBJECT_ATTR, USER);
        MockHttpServletResponse response = new MockHttpServletResponse();
        response.setStatus(403);

        interceptor.afterCompletion(request, response, null, null);

        assertThat(incremented).contains(
                RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER));
    }

    // ── 막힌 요청이 창을 연장하지 않는다 ──────────────────────────────

    /** preHandle 로 한 번 세고, 주어진 판정으로 끝낸다. */
    private void requestEndingWith(EnforcementDecision decision) throws Exception {
        login();
        MockHttpServletRequest request = request("POST", "/api/v1/recommend");
        interceptor.preHandle(request, new MockHttpServletResponse(), null);
        if (decision != null) {
            request.setAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR, decision);
        }
        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);
    }

    @Test
    void 제한된_요청은_세었던_것을_되돌린다() throws Exception {
        requestEndingWith(EnforcementDecision.THROTTLE);

        String key = RiskCounters.key(RiskEngine.COUNTER_COST, USER);
        assertThat(incremented).contains(key);
        assertThat(decremented).contains(key);
    }

    @Test
    void 차단된_요청도_되돌린다() throws Exception {
        requestEndingWith(EnforcementDecision.BLOCK);

        assertThat(decremented).contains(RiskCounters.key(RiskEngine.COUNTER_COST, USER));
    }

    @Test
    void 통과한_요청은_되돌리지_않는다() throws Exception {
        requestEndingWith(EnforcementDecision.ALLOW);

        assertThat(incremented).contains(RiskCounters.key(RiskEngine.COUNTER_COST, USER));
        assertThat(decremented).isEmpty();
    }

    @Test
    void 집행이_붙지_않은_환경에서는_되돌리지_않는다() throws Exception {
        requestEndingWith(null);

        assertThat(decremented).isEmpty();
    }

    @Test
    void 막힌_뒤_재시도를_반복해도_창이_늘지_않는다() throws Exception {
        // 이것이 고치려는 증상이다. 되돌리지 않으면 재시도 횟수만큼 창이 채워져
        // 가만히 기다리는 것 말고는 풀려날 방법이 없다.
        for (int retry = 1; retry <= 10; retry++) {
            requestEndingWith(EnforcementDecision.THROTTLE);
        }

        String key = RiskCounters.key(RiskEngine.COUNTER_COST, USER);
        long added = incremented.stream().filter(key::equals).count();
        long undone = decremented.stream().filter(key::equals).count();
        assertThat(added).isEqualTo(10);
        assertThat(undone).isEqualTo(10);
        assertThat(added - undone).isZero();
    }
}
