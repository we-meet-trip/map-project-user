package map.project.user.global.risk;

/**
 * PathClass — 요청 경로의 자원 등급
 *
 * 같은 횟수라도 어떤 경로를 불렀는지에 따라 위험의 무게가 다르다. 추천 생성은
 * 한 번이 모델 호출로 이어지고, 장소 조회는 그렇지 않다.
 *
 * COST 와 GENERAL 을 갈라 두어야 요청량 신호가 같은 요청을 두 번 세지 않는다.
 */
public enum PathClass {

    /** 고비용 생성 경로. 호출 자체가 외부 자원을 소모한다. */
    COST,

    /** 그 밖의 일반 경로. */
    GENERAL,

    /** 평가 대상이 아닌 경로. 인증 경로는 기존 RateLimitFilter 가 맡는다. */
    EXCLUDED
}
