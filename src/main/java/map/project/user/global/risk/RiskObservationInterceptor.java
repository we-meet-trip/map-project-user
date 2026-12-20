package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import map.project.user.global.config.RiskProperties;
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
    /** preHandle 이 올린 열쇠. 제한·차단으로 끝나면 afterCompletion 이 되돌린다. */
    static final String COUNTED_KEY_ATTR = "map.risk.counted-key";

    private final RiskProperties properties;
    private final PathClassifier classifier;
    private final RiskCounters counters;
    private final RiskEngine engine;

    public RiskObservationInterceptor(RiskProperties properties,
                                      PathClassifier classifier,
                                      RiskCounters counters,
                                      RiskEngine engine) {
        this.properties = properties;
        this.classifier = classifier;
        this.counters = counters;
        this.engine = engine;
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
        PathClass pathClass = classifier.classify(request.getMethod(), path);
        if (pathClass == PathClass.EXCLUDED) {
            return true;
        }

        request.setAttribute(SUBJECT_ATTR, userId);

        String countedKey;
        if (pathClass == PathClass.COST) {
            countedKey = RiskCounters.key(RiskEngine.COUNTER_COST, userId);
            counters.increment(countedKey,
                    window(properties.getCostPathSpike().getWindowSeconds()));
        } else {
            // 고비용 경로는 위에서 따로 센다. 여기서 또 세면 한 요청이 두 신호에 들어간다.
            countedKey = RiskCounters.key(RiskEngine.COUNTER_REQUEST, userId);
            counters.increment(countedKey,
                    window(properties.getRequestRateSpike().getWindowSeconds()));
        }
        request.setAttribute(COUNTED_KEY_ATTR, countedKey);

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
        undoCountIfRejected(request);
    }

    /**
     * 제한·차단으로 끝난 요청은 세었던 것을 되돌린다.
     *
     * 세는 자리가 집행보다 앞이라, 막힌 시도까지 창에 쌓인다. 그대로 두면 한 번
     * 걸린 사용자가 재시도만으로 창을 계속 채워, 가만히 기다리는 것 말고는
     * 풀려날 방법이 없다. 막힌 요청은 자원을 쓰지 않았으므로 세지 않는 것이 맞다.
     *
     * 되돌리는 쪽을 고른 이유는, 세는 시점을 집행 뒤로 미루면 지금 요청의 평가에
     * 그 수를 쓸 수 없어 순환이 생기기 때문이다.
     */
    private void undoCountIfRejected(HttpServletRequest request) {
        Object decision = request.getAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR);
        if (decision != EnforcementDecision.THROTTLE && decision != EnforcementDecision.BLOCK) {
            return;
        }
        if (request.getAttribute(COUNTED_KEY_ATTR) instanceof String key) {
            counters.decrement(key);
        }
    }

    /** 권한 거부는 응답이 정해진 뒤에야 알 수 있다. */
    private void countForbidden(HttpServletRequest request, HttpServletResponse response) {
        if (response.getStatus() != HttpStatus.FORBIDDEN.value()) {
            return;
        }
        // 위험 차단이 낸 403 은 세지 않는다. 이 신호는 "권한 없는 자원을 더듬고
        // 있다" 는 뜻인데, 차단 응답은 사용자가 더듬은 결과가 아니라 우리가 낸
        // 것이다. 이것을 세면 차단이 신호를 만들고 그 신호가 차단을 연장하는
        // 되먹임이 생겨, 한 번 걸린 사용자가 재시도만으로 창을 계속 늘린다.
        if (request.getAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR)
                == EnforcementDecision.BLOCK) {
            return;
        }
        if (!(request.getAttribute(SUBJECT_ATTR) instanceof Long userId)) {
            return;
        }
        counters.increment(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, userId),
                window(properties.getForbiddenPathRetry().getWindowSeconds()));
    }

    // 거절된 토큰 집계는 RiskAuthFailureFilter 로 옮겼다. 거절된 토큰 요청은
    // 익명이 되어 약관 검사 인터셉터(order 0)가 먼저 끊고, auth.enforced=true 면
    // 보안 필터가 401 을 먼저 준다. 어느 쪽이든 여기까지 오지 않아 집계가 돌지
    // 않았다. 필터는 인가보다 앞에 서므로 두 경우 모두 세어진다.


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
