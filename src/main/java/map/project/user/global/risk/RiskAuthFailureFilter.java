package map.project.user.global.risk;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.security.JwtAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * RiskAuthFailureFilter — 거절된 토큰을 센다
 *
 * 인터셉터가 아니라 서블릿 필터인 이유가 있다. 거절된 토큰을 들고 온 요청은
 * 익명이 되는데, 그러면 디스패처에 닿기도 전에 끊긴다.
 *
 *   - 약관 검사 인터셉터(order 0)가 익명 요청에 INVALID_TOKEN 을 던진다.
 *     앞 인터셉터가 끊으면 뒤 인터셉터는 preHandle 도 afterCompletion 도
 *     불리지 않으므로, order 1 에서 세던 집계가 통째로 돌지 않았다.
 *   - auth.enforced=true 면 보안 필터가 401 을 먼저 주어 디스패처까지 오지도
 *     않는다.
 *
 * 그래서 JwtAuthenticationFilter 바로 뒤, 인가 필터보다 앞에 선다. 이 자리는
 * 인터셉터 등록 순서와 인가 결과 어느 쪽에도 흔들리지 않는다.
 *
 * 역할 경계: 세기만 한다. 어떤 경우에도 요청을 막지 않는다.
 */
public class RiskAuthFailureFilter extends OncePerRequestFilter {

    private final RiskProperties properties;
    private final PathClassifier classifier;
    private final RiskCounters counters;
    private final RiskSubjectResolver subjectResolver;

    public RiskAuthFailureFilter(RiskProperties properties, PathClassifier classifier,
                                 RiskCounters counters, RiskSubjectResolver subjectResolver) {
        this.properties = properties;
        this.classifier = classifier;
        this.counters = counters;
        this.subjectResolver = subjectResolver;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        try {
            count(request);
        } catch (RuntimeException e) {
            // 세다가 터져도 요청은 간다. 관측이 서비스를 멈추게 두지 않는다.
            logger.warn("risk auth failure counting skipped: " + e.getClass().getSimpleName());
        }
        chain.doFilter(request, response);
    }

    /**
     * 거절된 토큰을 센다.
     *
     * 위조·훼손 토큰은 주체를 믿을 수 없어 세지 않는다. 그 구간은 관문의 주소
     * 기준 제한이 맡는다.
     */
    private void count(HttpServletRequest request) {
        if (!properties.isEnabled()) {
            return;
        }
        String path = classifier.normalize(request);
        // 평가 범위는 인터셉터와 같게 둔다. 자리를 옮긴 것이지 보는 범위를 넓힌
        // 것이 아니다.
        if (!path.startsWith("/api/v1/")) {
            return;
        }
        Object rejected = request.getAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR);
        if (!(rejected instanceof ErrorCode code)) {
            return;
        }
        // 인증 경로는 세지 않는다. 토큰이 만료돼 재발급을 받으러 가는 것은 정상
        // 흐름인데, 그때 묵은 토큰이 머리에 함께 실려 온다. 이것을 실패로 세면
        // 토큰이 만료된 모든 사용자가 가만히 있어도 위험 점수를 쌓는다.
        if (classifier.classify(request.getMethod(), path) == PathClass.EXCLUDED) {
            return;
        }
        if (code != ErrorCode.EXPIRED_TOKEN && code != ErrorCode.BLACKLISTED_TOKEN) {
            return;
        }
        subjectResolver.resolve(request).ifPresent(userId ->
                counters.increment(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, userId),
                        Duration.ofSeconds(properties.getAuthFailBurst().getWindowSeconds())));
    }
}
