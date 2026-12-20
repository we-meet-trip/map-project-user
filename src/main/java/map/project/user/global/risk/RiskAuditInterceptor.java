package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import map.project.user.global.config.RiskProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.servlet.HandlerInterceptor;

/**
 * RiskAuditInterceptor — 판정 결과를 남긴다
 *
 * 역할 A(RiskObservationInterceptor)가 세운 평가 결과와
 * 역할 B(RiskEnforcementInterceptor)가 내린 집행 결과를 afterCompletion 에서
 * 읽어 구조화 로그로 기록한다.
 *
 * 이 기록이 있어야 "막았다"는 주장을 뒷받침할 수 있고,
 * 오탐 여부를 확인해 A 가 임계값을 조정할 수 있다.
 *
 * 기록 금지: 토큰·비밀번호·Authorization 헤더·요청 본문.
 * 사용자는 내부 식별자(user_id)로만 나타난다.
 */
public class RiskAuditInterceptor implements HandlerInterceptor {

    private static final Logger log = LoggerFactory.getLogger(RiskAuditInterceptor.class);

    /**
     * 기록 한 줄을 가리키는 식별자. 서버가 요청마다 새로 만든다.
     *
     * 요청자가 보낸 X-Request-Id 같은 헤더는 쓰지 않는다. 받아 쓰면 남의 기록과
     * 같은 번호를 붙이거나 기록을 서로 섞을 수 있다(6-2 클라이언트 값 불신).
     */
    static final String REQUEST_ID_ATTR = "map.risk.request-id";

    private final RiskProperties properties;

    public RiskAuditInterceptor(RiskProperties properties) {
        this.properties = properties;
    }

    /**
     * 식별자만 붙이고 언제나 통과시킨다. 이 인터셉터는 아무것도 막지 않는다.
     *
     * 맨 앞(order -1)에 등록되므로 뒤에서 집행이 요청을 멈춰도 식별자는 이미 붙어 있다.
     */
    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (properties.isEnabled()) {
            request.setAttribute(REQUEST_ID_ATTR, UUID.randomUUID().toString());
        }
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                Object handler, Exception ex) {
        if (!properties.isEnabled()) {
            return;
        }

        Object assessmentAttr = request.getAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR);
        if (!(assessmentAttr instanceof RiskAssessment assessment)) {
            // 평가 대상이 아님 — 비로그인·인증경로·기능꺼짐
            return;
        }

        Object decisionAttr = request.getAttribute(RiskEnforcementInterceptor.ENFORCEMENT_ATTR);
        EnforcementDecision decision = (decisionAttr instanceof EnforcementDecision d) ? d : null;

        Object subjectAttr = request.getAttribute(RiskObservationInterceptor.SUBJECT_ATTR);
        Long userId = (subjectAttr instanceof Long id) ? id : null;

        log.info("risk.audit"
                        + " user_id={} method={} path={}"
                        + " score={} level={} signals={} policy_version={} evaluated_at={}"
                        + " decision={} degraded={} request_id={}",
                userId,
                request.getMethod(),
                request.getRequestURI(),
                assessment.score(),
                assessment.level(),
                signalCodes(assessment),
                assessment.policyVersion(),
                assessment.evaluatedAt(),
                decision,
                assessment.degraded(),
                request.getAttribute(REQUEST_ID_ATTR));
    }

    /**
     * 발동한 신호를 기록용 문자열로 만든다.
     *
     * 코드만 남기면 "걸렸다" 는 알아도 "얼마나 넘겨서 걸렸는지" 를 모른다. 정상
     * 사용자가 임계를 간신히 넘은 것과 한참 넘긴 것은 임계값을 올릴지 내릴지에
     * 정반대 근거가 되므로, 관측값과 임계값을 함께 남긴다.
     */
    private String signalCodes(RiskAssessment assessment) {
        if (assessment.signals().isEmpty()) {
            return assessment.reasons().toString();
        }
        return assessment.signals().stream()
                .map(RiskAuditInterceptor::describe)
                .toList()
                .toString();
    }

    /** 파생 신호는 셀 값이 없어 코드만 남긴다. */
    private static String describe(SignalHit hit) {
        if (hit.threshold() <= 0) {
            return hit.code().name();
        }
        return hit.code().name() + "(" + hit.observed() + "/" + hit.threshold() + ")";
    }
}
