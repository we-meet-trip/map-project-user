package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.security.JwtAuthenticationFilter;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * RiskObservationInterceptor — 요청을 보고 세고 평가하되, 막지는 않는다
 *
 * preHandle 이 분기 없이 늘 true 를 돌려준다. 차단하는 코드가 아예 없으므로
 * 역할 경계가 문서가 아니라 구조로 지켜진다. 집행을 붙일 때는 이 파일을 고치지
 * 말고 뒤 순서로 인터셉터를 하나 더 두어 ASSESSMENT_ATTR 를 읽으면 된다.
 *
 * 빈으로 등록하지 않고 설정 클래스가 직접 만든다. @WebMvcTest 슬라이스는
 * HandlerInterceptor 타입 빈을 끌어가므로, 빈으로 두면 웹 계층만 띄우는 기존
 * 테스트들이 위험 평가 설정까지 요구하게 된다. 기존 약관 인터셉터와 같은 방식이다.
 *
 * 세는 시점이 둘로 갈린다. 요청량은 들어올 때 세야 하고, 권한 거부와 토큰 거절은
 * 결과가 나와야 알 수 있어 끝난 뒤에 센다.
 *
 * 끝난 뒤에 세는 두 가지는 들어올 때의 판단을 다시 밟아야 한다. preHandle 이 일찍
 * 돌아선 요청에도 afterCompletion 은 불리기 때문이다.
 */
public class RiskObservationInterceptor implements HandlerInterceptor {

    /** 평가 결과를 담아 두는 요청 속성. 집행 담당이 읽는 자리다. */
    public static final String ASSESSMENT_ATTR = "map.risk.assessment";

    /** 끝난 뒤에 셀 때 쓰려고 들어올 때 확인한 주체를 적어 둔다. */
    static final String SUBJECT_ATTR = "map.risk.subject";

    private final RiskProperties properties;
    private final PathClassifier classifier;
    private final RiskCounters counters;
    private final RiskEngine engine;
    private final RiskSubjectResolver subjectResolver;

    public RiskObservationInterceptor(RiskProperties properties,
                                      PathClassifier classifier,
                                      RiskCounters counters,
                                      RiskEngine engine,
                                      RiskSubjectResolver subjectResolver) {
        this.properties = properties;
        this.classifier = classifier;
        this.counters = counters;
        this.engine = engine;
        this.subjectResolver = subjectResolver;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!properties.isEnabled() || "OPTIONS".equals(request.getMethod())) {
            return true;
        }
        Long userId = authenticatedUserId();
        if (userId == null) {
            // 주인 없는 요청은 평가하지 않는다. 주소 기준 제한은 관문과
            // RateLimitFilter 가 이미 맡고 있어 여기서 또 세면 같은 사건을 두 번 센다.
            return true;
        }
        String path = classifier.normalize(request);
        PathClass pathClass = classifier.classify(path);
        if (pathClass == PathClass.EXCLUDED) {
            return true;
        }

        request.setAttribute(SUBJECT_ATTR, userId);

        if (pathClass == PathClass.COST) {
            counters.increment(RiskCounters.key(RiskEngine.COUNTER_COST, userId),
                    window(properties.getCostPathSpike().getWindowSeconds()));
        } else {
            // 고비용 경로는 위에서 따로 센다. 여기서 또 세면 한 요청이 두 신호에 들어간다.
            counters.increment(RiskCounters.key(RiskEngine.COUNTER_REQUEST, userId),
                    window(properties.getRequestRateSpike().getWindowSeconds()));
        }

        RiskContext context = new RiskContext(userId, request.getMethod(), path, pathClass, Instant.now());
        request.setAttribute(ASSESSMENT_ATTR, engine.assess(context));
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        if (!properties.isEnabled()) {
            return;
        }
        countForbidden(request, response);
        countRejectedToken(request);
    }

    /** 권한 거부는 응답이 정해진 뒤에야 알 수 있다. */
    private void countForbidden(HttpServletRequest request, HttpServletResponse response) {
        if (response.getStatus() != HttpStatus.FORBIDDEN.value()) {
            return;
        }
        if (!(request.getAttribute(SUBJECT_ATTR) instanceof Long userId)) {
            return;
        }
        counters.increment(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, userId),
                window(properties.getForbiddenPathRetry().getWindowSeconds()));
    }

    /**
     * 거절된 토큰을 센다.
     *
     * 토큰을 읽는 비용은 거절된 요청에서만 든다. 정상 요청은 이 분기에 들어오지
     * 않는다. 위조·훼손 토큰은 주체를 믿을 수 없어 세지 않는다 — 그 구간은
     * 관문의 주소 기준 제한이 맡는다.
     */
    private void countRejectedToken(HttpServletRequest request) {
        Object rejected = request.getAttribute(JwtAuthenticationFilter.REJECTED_TOKEN_ATTR);
        if (!(rejected instanceof ErrorCode code)) {
            return;
        }
        // 인증 경로는 세지 않는다. 토큰이 만료돼 재발급을 받으러 가는 것은 정상
        // 흐름인데, 그때 묵은 토큰이 머리에 함께 실려 온다. 이것을 실패로 세면
        // 토큰이 만료된 모든 사용자가 가만히 있어도 위험 점수를 쌓는다.
        if (classifier.classify(classifier.normalize(request)) == PathClass.EXCLUDED) {
            return;
        }
        if (code != ErrorCode.EXPIRED_TOKEN && code != ErrorCode.BLACKLISTED_TOKEN) {
            return;
        }
        subjectResolver.resolve(request).ifPresent(userId ->
                counters.increment(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, userId),
                        window(properties.getAuthFailBurst().getWindowSeconds())));
    }

    private static Duration window(int seconds) {
        return Duration.ofSeconds(seconds);
    }

    /** 인증을 마친 주체. 없으면 null. */
    private static Long authenticatedUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            return null;
        }
        return auth.getPrincipal() instanceof Long userId ? userId : null;
    }
}
