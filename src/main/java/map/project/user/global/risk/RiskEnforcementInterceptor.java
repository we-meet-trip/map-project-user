package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.exception.ErrorResponse;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.web.servlet.HandlerInterceptor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

public class RiskEnforcementInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RiskEnforcementInterceptor.class);
    static final String ENFORCEMENT_ATTR = "map.risk.enforcement";

    private final PathClassifier classifier;
    private final RiskEnforcementPolicy policy;
    private final ObjectMapper objectMapper;

    public RiskEnforcementInterceptor(PathClassifier classifier, RiskEnforcementPolicy policy, ObjectMapper objectMapper) {
        this.classifier = classifier;
        this.policy = policy;
        this.objectMapper = objectMapper.copy().registerModule(new JavaTimeModule());
        
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) throws Exception {
        // A가 평가 결과를 넣어뒀는지 확인. null이면 평가 대상이 아님 → 통과
        Object attr = request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR);
        if (!(attr instanceof RiskAssessment assessment)) {
            return true;
        }

        PathClass pathClass = classifier.classify(request.getMethod(), classifier.normalize(request));
        EnforcementDecision decision = policy.decide(pathClass, assessment);

        request.setAttribute(ENFORCEMENT_ATTR, decision);

        return switch (decision) {
            case ALLOW -> true;
            case ALLOW_WITH_WARN -> {
                log.warn("위험 평가 실패 — 허용: path={}", request.getRequestURI());
                yield true;
            }
            case THROTTLE -> {
                log.info("집행=THROTTLE path={} level={}", request.getRequestURI(), assessment.level());
                ErrorResponse body = ErrorResponse.of(ErrorCode.RATE_LIMIT_EXCEEDED);
                response.setStatus(ErrorCode.RATE_LIMIT_EXCEEDED.getHttpStatus().value());
                response.setHeader("Retry-After", "60");
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding("UTF-8");
                objectMapper.writeValue(response.getWriter(), body);
                yield false;
            }
            case BLOCK -> {
                log.info("집행=BLOCK path={} level={} degraded={}", request.getRequestURI(), assessment.level(), assessment.degraded());
                ErrorResponse body = ErrorResponse.of(ErrorCode.RISK_BLOCKED);
                response.setStatus(ErrorCode.RISK_BLOCKED.getHttpStatus().value());
                response.setContentType(MediaType.APPLICATION_JSON_VALUE);
                response.setCharacterEncoding("UTF-8");
                objectMapper.writeValue(response.getWriter(), body);
                yield false;
            }
        };
    }
}