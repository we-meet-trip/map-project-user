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

    private final RiskObservationInterceptor interceptor =
            new RiskObservationInterceptor(properties, classifier, counters, engine, subjectResolver);

    {
        when(counters.readAll(anyList())).thenReturn(Optional.of(java.util.Map.of()));
        when(counters.increment(any(), any())).thenAnswer(call -> {
            incremented.add(call.getArgument(0));
            return Optional.of(1L);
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
    void 만료된_토큰으로_온_요청은_주체를_찾아_실패를_센다() {
        MockHttpServletRequest request = request("GET", "/api/v1/places");
        request.setAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR, ErrorCode.EXPIRED_TOKEN);
        when(subjectResolver.resolve(any())).thenReturn(Optional.of(USER));

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        assertThat(incremented).containsExactly(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, USER));
    }

    @Test
    void 폐기된_토큰도_같은_방식으로_센다() {
        MockHttpServletRequest request = request("GET", "/api/v1/places");
        request.setAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR, ErrorCode.BLACKLISTED_TOKEN);
        when(subjectResolver.resolve(any())).thenReturn(Optional.of(USER));

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        assertThat(incremented).containsExactly(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, USER));
    }

    @Test
    void 인증_경로에서_거절된_토큰은_세지_않는다() {
        // 토큰이 만료돼 재발급을 받으러 가는 것은 정상 흐름이고, 그때 묵은 토큰이
        // 머리에 함께 실려 온다. 이것을 실패로 세면 토큰이 만료된 모든 사용자가
        // 가만히 있어도 위험 점수를 쌓는다.
        MockHttpServletRequest request = request("POST", "/api/v1/auth/token/refresh");
        request.setAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR, ErrorCode.EXPIRED_TOKEN);
        when(subjectResolver.resolve(any())).thenReturn(Optional.of(USER));

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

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
    void 토큰_거절_표시가_없으면_주체를_읽지_않는다() {
        // 정상 요청에서 토큰을 다시 파싱하는 비용이 들지 않아야 한다.
        MockHttpServletRequest request = request("GET", "/api/v1/places");

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        verify(subjectResolver, never()).resolve(any());
    }

    @Test
    void 관찰_구간이_설정값_그대로_카운터_수명이_된다() throws Exception {
        login();

        interceptor.preHandle(request("POST", "/api/v1/recommend"), new MockHttpServletResponse(), null);

        verify(counters).increment(RiskCounters.key(RiskEngine.COUNTER_COST, USER),
                Duration.ofSeconds(properties.getCostPathSpike().getWindowSeconds()));
    }
}
