package map.project.user.global.risk;

/**
 * SignalHit — 발동한 신호 하나
 *
 * 코드와 점수만 남기면 "왜 이 점수가 나왔는지" 를 나중에 설명할 수 없다.
 * 관측값과 임계값을 함께 담아, 기록만 보고도 판정을 재현할 수 있게 한다.
 *
 * code: 신호 종류.
 * score: 이 신호가 더한 점수.
 * observed: 관측한 횟수. 파생 신호는 0.
 * threshold: 발동 기준. 파생 신호는 0.
 */
public record SignalHit(
        RiskSignalCode code,
        int score,
        long observed,
        long threshold
) {
    /** 카운터 기반 신호. */
    public static SignalHit of(RiskSignalCode code, int score, long observed, long threshold) {
        return new SignalHit(code, score, observed, threshold);
    }

    /** 다른 신호에서 파생된 신호 — 셀 값이 없다. */
    public static SignalHit derived(RiskSignalCode code, int score) {
        return new SignalHit(code, score, 0L, 0L);
    }
}
