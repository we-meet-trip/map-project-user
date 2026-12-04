package map.project.user.global.risk;

/**
 * RiskLevel — 요청 하나의 위험 등급
 *
 * 점수를 그대로 넘기지 않고 등급으로 한 번 접는다. 집행 쪽이 숫자의 의미를
 * 다시 해석하지 않아도 되고, 임계값을 조정해도 집행 코드가 영향을 받지 않는다.
 *
 * 구간은 risk.level.medium-from / high-from 설정이 정한다.
 */
public enum RiskLevel {
    LOW,
    MEDIUM,
    HIGH
}
