package map.project.user.global.risk;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.config.RiskProperties.Signal;
import org.springframework.stereotype.Component;

/**
 * RiskEngine — 요청 하나의 위험 점수와 등급, 그 근거를 만든다
 *
 * 하는 일은 여기까지다. 허용할지 막을지는 정하지 않는다. 그 판단은 이 결과를
 * 받는 쪽의 몫이고, 그래야 임계값을 손봐도 집행 규칙이 흔들리지 않는다.
 *
 * 신호 네 개가 모두 "구간 안의 횟수가 기준을 넘었는가" 라는 같은 모양이라,
 * 신호마다 클래스를 두는 대신 설정에 적힌 정의를 훑는다. 신호를 늘릴 때 설정만
 * 늘리면 된다. 다섯 번째 신호만 다른 신호의 결과에서 파생된다.
 */
@Component
public class RiskEngine {

    static final String COUNTER_AUTH_FAIL = "authfail";
    static final String COUNTER_FORBIDDEN = "forbidden";
    static final String COUNTER_COST      = "cost";
    static final String COUNTER_REQUEST   = "req";

    private final RiskProperties properties;
    private final RiskCounters counters;

    public RiskEngine(RiskProperties properties, RiskCounters counters) {
        this.properties = properties;
        this.counters = counters;
    }

    /**
     * 맥락 하나를 평가한다.
     *
     * 주체가 없는 맥락은 평가하지 않는다. 셀 기준이 사용자이므로 주체가 없으면
     * 셀 수가 없고, 억지로 세면 주인 없는 요청들이 한 칸을 함께 쓰게 된다.
     * 주소 기준 제한은 관문과 RateLimitFilter 가 이미 맡고 있다.
     *
     * 카운터를 읽지 못하면 점수를 지어내지 않고 "평가하지 못함" 으로 돌려준다.
     */
    public RiskAssessment assess(RiskContext context) {
        String policyVersion = properties.getPolicyVersion();
        if (context == null || context.userId() == null) {
            return RiskAssessment.unavailable(policyVersion, Instant.now());
        }
        Instant at = context.requestedAt() != null ? context.requestedAt() : Instant.now();
        String version = policyVersion;

        String authFailKey  = RiskCounters.key(COUNTER_AUTH_FAIL, context.userId());
        String forbiddenKey = RiskCounters.key(COUNTER_FORBIDDEN, context.userId());
        String costKey      = RiskCounters.key(COUNTER_COST, context.userId());
        String requestKey   = RiskCounters.key(COUNTER_REQUEST, context.userId());

        Optional<Map<String, Long>> read = counters.readAll(
                List.of(authFailKey, forbiddenKey, costKey, requestKey));
        if (read.isEmpty()) {
            return RiskAssessment.unavailable(version, at);
        }
        Map<String, Long> counts = read.get();

        List<SignalHit> hits = new ArrayList<>();
        boolean authFail  = add(hits, RiskSignalCode.AUTH_FAIL_BURST,
                properties.getAuthFailBurst(), counts.get(authFailKey));
        boolean forbidden = add(hits, RiskSignalCode.FORBIDDEN_PATH_RETRY,
                properties.getForbiddenPathRetry(), counts.get(forbiddenKey));
        add(hits, RiskSignalCode.COST_PATH_SPIKE,
                properties.getCostPathSpike(), counts.get(costKey));
        add(hits, RiskSignalCode.REQUEST_RATE_SPIKE,
                properties.getRequestRateSpike(), counts.get(requestKey));

        // 실패가 쌓인 주체가 곧바로 비싼 경로를 부르는 것은 앞의 신호들과 다른
        // 사건이다. 각각으로는 기준에 못 미쳐도 겹치면 의미가 달라진다.
        if ((authFail || forbidden) && context.pathClass() == PathClass.COST) {
            hits.add(SignalHit.derived(RiskSignalCode.SENSITIVE_AFTER_FAIL,
                    properties.getSensitiveAfterFailScore()));
        }

        if (hits.isEmpty()) {
            return RiskAssessment.none(version, at);
        }

        int score = 0;
        for (SignalHit hit : hits) {
            score += hit.score();
        }
        score = Math.min(score, properties.getMaxScore());

        List<RiskSignalCode> reasons = hits.stream().map(SignalHit::code).toList();
        return new RiskAssessment(score, levelOf(score), List.copyOf(hits), reasons,
                false, version, at);
    }

    /** 기준을 넘었으면 목록에 더하고 넘었는지를 돌려준다. */
    private static boolean add(List<SignalHit> hits, RiskSignalCode code,
                               Signal signal, Long observed) {
        if (signal == null || observed == null || signal.getThreshold() <= 0) {
            return false;
        }
        if (observed < signal.getThreshold()) {
            return false;
        }
        hits.add(SignalHit.of(code, signal.getScore(), observed, signal.getThreshold()));
        return true;
    }

    /** 점수를 등급으로 접는다. 경계값은 그 등급에 든다. */
    public RiskLevel levelOf(int score) {
        if (score >= properties.getLevel().getHighFrom()) {
            return RiskLevel.HIGH;
        }
        if (score >= properties.getLevel().getMediumFrom()) {
            return RiskLevel.MEDIUM;
        }
        return RiskLevel.LOW;
    }
}
