package map.project.user.global.risk;

/**
 * RiskSignalCode — 위험 신호와 평가 상태를 가리키는 고정 코드
 *
 * 사람이 읽는 설명 대신 이 코드를 기록·전달한다. 문구를 고쳐도 집행 쪽 분기와
 * 지난 기록의 해석이 깨지지 않는다.
 *
 * 앞의 다섯은 실제 신호이고, 뒤의 둘은 신호가 아니라 평가 결과의 상태다.
 */
public enum RiskSignalCode {

    /** 만료·폐기된 토큰으로 짧은 시간에 반복 호출. */
    AUTH_FAIL_BURST,

    /** 권한이 없는 자원에 반복 접근(403 반복). */
    FORBIDDEN_PATH_RETRY,

    /** 고비용 경로를 짧은 시간에 과다 호출. */
    COST_PATH_SPIKE,

    /** 고비용을 제외한 일반 경로의 요청량이 기준을 넘음. */
    REQUEST_RATE_SPIKE,

    /** 실패 신호가 살아 있는 상태에서 고비용 경로에 접근. */
    SENSITIVE_AFTER_FAIL,

    /** 발동한 신호가 하나도 없음. */
    NO_SIGNAL,

    /** 카운터를 읽지 못해 평가하지 못함. */
    EVAL_UNAVAILABLE
}
