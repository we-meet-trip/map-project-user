package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.HandlerInterceptor;

public class RiskEnforcementInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RiskEnforcementInterceptor.class);

    private final PathClassifier classifier;
    private final RiskEnforcementPolicy policy;

    public RiskEnforcementInterceptor(PathClassifier classifier, RiskEnforcementPolicy policy) {
        this.classifier = classifier;
        this.policy = policy;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // A가 평가 결과를 넣어뒀는지 확인. null이면 평가 대상이 아님 → 통과
        Object attr = request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR);
        if (!(attr instanceof RiskAssessment assessment)) {
            return true;
        }

        PathClass pathClass = classifier.classify(classifier.normalize(request));
        EnforcementDecision decision = policy.decide(pathClass, assessment);

        return switch (decision) {
            case ALLOW -> true;
            case ALLOW_WITH_WARN -> {
                log.warn("위험 평가 실패 — 허용: path={}", request.getRequestURI());
                yield true;
            }
            case THROTTLE -> {
                // 3단계에서 채울 것
                yield false;
            }
            case BLOCK -> {
                // TODO: 403 응답 작성
                yield false;
            }
        };
    }
}