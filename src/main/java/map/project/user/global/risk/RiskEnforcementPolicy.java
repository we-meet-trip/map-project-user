package map.project.user.global.risk;

// 판정표를 그대로 코드로 옮긴 것.
public class RiskEnforcementPolicy {
    // 입력 두 개를 받아 판정 결과 하나를 돌려준다.
    // 입력 - PathClass (COST or GENERAL)  +  RiskAssessment (level, degraded)
    // 출력 - EnforcementDecision (ALLOW / THROTTLE / BLOCK / ALLOW_WITH_WARN)
    public EnforcementDecision decide(PathClass pathClass, RiskAssessment assessment) {
        if (assessment.degraded()) {
            //degraded 처리
            if (pathClass == PathClass.COST) {
                return EnforcementDecision.BLOCK;
            }
            else {
                return EnforcementDecision.ALLOW_WITH_WARN;
            }
            
        }

        if (pathClass == PathClass.COST) {
            return switch (assessment.level()){
                case LOW -> EnforcementDecision.ALLOW;
                case MEDIUM -> EnforcementDecision.THROTTLE;
                default ->EnforcementDecision.BLOCK;
            };
        }

        if (pathClass == PathClass.GENERAL) {
            return switch (assessment.level()){
                case LOW -> EnforcementDecision.ALLOW;
                case MEDIUM -> EnforcementDecision.ALLOW;
                default ->EnforcementDecision.THROTTLE;
            };
        }

        throw new IllegalArgumentException("집행 대상이 아닌 경로: " + pathClass);
    }
}
