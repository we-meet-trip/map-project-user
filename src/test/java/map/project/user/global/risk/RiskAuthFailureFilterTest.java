package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import jakarta.servlet.ServletException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.exception.CustomException;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.security.JwtAuthenticationFilter;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * 거절된 토큰 집계가 실제 체인에서 도는지 본다.
 *
 * 전에는 인터셉터 afterCompletion 에서 셌는데, 거절된 토큰 요청은 익명이 되어
 * 약관 검사 인터셉터(order 0)가 먼저 끊었다. 앞 인터셉터가 끊으면 뒤 인터셉터는
 * preHandle 도 afterCompletion 도 불리지 않아 집계가 통째로 돌지 않았다.
 * 기존 테스트는 afterCompletion 을 직접 불러서 이 구조를 보지 못했다.
 */
class RiskAuthFailureFilterTest {

    private static final Long USER = 7L;

    private final RiskProperties properties = new RiskProperties();
    private final RiskCounters counters = mock(RiskCounters.class);
    private final RiskSubjectResolver subjectResolver = mock(RiskSubjectResolver.class);
    private final PathClassifier classifier = new PathClassifier(properties);

    private final List<String> incremented = new ArrayList<>();

    private final RiskAuthFailureFilter filter =
            new RiskAuthFailureFilter(properties, classifier, counters, subjectResolver);

    {
        when(counters.increment(any(), any())).thenAnswer(call -> {
            incremented.add(call.getArgument(0));
            return Optional.of(1L);
        });
        when(subjectResolver.resolve(any())).thenReturn(Optional.of(USER));
    }

    private MockHttpServletRequest rejected(String method, String uri, ErrorCode code) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR, code);
        return request;
    }

    private void run(MockHttpServletRequest request) throws ServletException, IOException {
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
    }

    private String authFailKey() {
        return RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, USER);
    }

    // ── 이 자리로 옮긴 이유를 지키는 테스트 ─────────────────────────────

    @Test
    void 약관_인터셉터가_먼저_끊어도_집계는_돈다() throws Exception {
        // 약관 검사 인터셉터는 익명 요청에 예외를 던진다. 필터는 디스패처보다
        // 앞이라 그 예외와 무관하게 이미 세고 지나간 뒤다.
        HandlerInterceptor policyLike = new HandlerInterceptor() {
            @Override
            public boolean preHandle(jakarta.servlet.http.HttpServletRequest req,
                                     jakarta.servlet.http.HttpServletResponse res, Object handler) {
                throw new CustomException(ErrorCode.INVALID_TOKEN);
            }
        };

        MockHttpServletRequest request = rejected("POST", "/api/v1/recommend", ErrorCode.EXPIRED_TOKEN);
        run(request);

        assertThat(incremented).contains(authFailKey());

        // 뒤이어 인터셉터가 끊기더라도 이미 센 것은 그대로다.
        assertThat(catchThrown(policyLike, request)).isInstanceOf(CustomException.class);
        assertThat(incremented).contains(authFailKey());
    }

    private Throwable catchThrown(HandlerInterceptor interceptor, MockHttpServletRequest request) {
        try {
            interceptor.preHandle(request, new MockHttpServletResponse(), null);
            return null;
        } catch (Exception e) {
            return e;
        }
    }

    @Test
    void 요청은_어떤_경우에도_통과시킨다() throws Exception {
        // 역할 경계 — 이 필터는 세기만 한다.
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(rejected("POST", "/api/v1/recommend", ErrorCode.EXPIRED_TOKEN),
                new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void 세다가_터져도_요청은_통과한다() throws Exception {
        when(counters.increment(any(), any())).thenThrow(new IllegalStateException("redis down"));

        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(rejected("POST", "/api/v1/recommend", ErrorCode.EXPIRED_TOKEN),
                new MockHttpServletResponse(), chain);

        assertThat(chain.getRequest()).isNotNull();
    }

    // ── 옮기기 전 인터셉터에 있던 판단을 그대로 지킨다 ──────────────────

    @Test
    void 만료된_토큰은_인증_실패로_센다() throws Exception {
        run(rejected("POST", "/api/v1/recommend", ErrorCode.EXPIRED_TOKEN));

        assertThat(incremented).contains(authFailKey());
    }

    @Test
    void 블랙리스트_토큰도_인증_실패로_센다() throws Exception {
        run(rejected("POST", "/api/v1/recommend", ErrorCode.BLACKLISTED_TOKEN));

        assertThat(incremented).contains(authFailKey());
    }

    @Test
    void 인증_경로에서_거절된_토큰은_세지_않는다() throws Exception {
        // 재발급을 받으러 갈 때 묵은 토큰이 함께 실려 온다. 이것을 실패로 세면
        // 토큰이 만료된 모든 사용자가 가만히 있어도 점수를 쌓는다.
        run(rejected("POST", "/api/v1/auth/reissue", ErrorCode.EXPIRED_TOKEN));

        assertThat(incremented).isEmpty();
    }

    @Test
    void 위조_토큰은_주체를_믿을_수_없어_세지_않는다() throws Exception {
        run(rejected("POST", "/api/v1/recommend", ErrorCode.INVALID_TOKEN));

        assertThat(incremented).isEmpty();
    }

    @Test
    void 거절_표시가_없으면_아무것도_하지_않는다() throws Exception {
        run(new MockHttpServletRequest("POST", "/api/v1/recommend"));

        assertThat(incremented).isEmpty();
    }

    @Test
    void 기능이_꺼져_있으면_세지_않는다() throws Exception {
        properties.setEnabled(false);

        run(rejected("POST", "/api/v1/recommend", ErrorCode.EXPIRED_TOKEN));

        assertThat(incremented).isEmpty();
    }

    @Test
    void 평가_범위_밖_경로는_세지_않는다() throws Exception {
        // 자리를 옮긴 것이지 보는 범위를 넓힌 것이 아니다.
        run(rejected("GET", "/actuator/health", ErrorCode.EXPIRED_TOKEN));

        assertThat(incremented).isEmpty();
    }
}
