package map.project.user.global.risk;

import java.time.Instant;
import java.util.List;

/**
 * RiskAssessment — 평가 결과. 집행 담당이 읽는 계약이다.
 *
 * 이 값은 "무엇을 하라" 가 아니라 "지금 이 요청이 얼마나 위험해 보이는가" 만
 * 말한다. 허용·제한·차단은 이 결과를 받는 쪽이 정한다.
 *
 * score: 0~100. 발동한 신호 점수의 합이며 상한에서 잘린다.
 * level: 점수를 접은 등급.
 * signals: 발동한 신호 목록. 없으면 빈 목록.
 * reasons: 사유 코드. 신호가 없으면 NO_SIGNAL, 평가 실패면 EVAL_UNAVAILABLE.
 * degraded: 카운터를 읽지 못해 평가가 온전하지 않음. 받는 쪽이 보수적으로 다룰 근거.
 * policyVersion: 판정에 쓴 설정 판. 지난 판정을 재현할 때 쓴다.
 * evaluatedAt: 평가 시각.
 *
 * 민감 정보를 담지 않는다 — 토큰·비밀번호·개인정보·요청 본문은 들어가지 않고,
 * 사용자는 내부 식별자로만 나타난다.
 */
public record RiskAssessment(
        int score,
        RiskLevel level,
        List<SignalHit> signals,
        List<RiskSignalCode> reasons,
        boolean degraded,
        String policyVersion,
        Instant evaluatedAt
) {
    /** 발동한 신호가 없는 정상 요청. */
    public static RiskAssessment none(String policyVersion, Instant at) {
        return new RiskAssessment(0, RiskLevel.LOW, List.of(),
                List.of(RiskSignalCode.NO_SIGNAL), false, policyVersion, at);
    }

    /**
     * 카운터를 읽지 못해 평가하지 못한 경우.
     *
     * 점수를 0 으로 두되 degraded 로 표시한다. 여기서 임의로 높은 점수를 주면
     * 저장소 장애가 그대로 사용자 차단으로 번진다. 어떻게 다룰지는 받는 쪽이 정한다.
     */
    public static RiskAssessment unavailable(String policyVersion, Instant at) {
        return new RiskAssessment(0, RiskLevel.LOW, List.of(),
                List.of(RiskSignalCode.EVAL_UNAVAILABLE), true, policyVersion, at);
    }
}
