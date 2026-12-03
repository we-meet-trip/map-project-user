package map.project.user.global.risk;

import java.time.Instant;

/**
 * RiskContext — 위험 평가에 넣는 입력
 *
 * 전부 서버가 직접 확보한 값만 담는다. 요청이 들고 온 위험 관련 헤더는 쓰지
 * 않는다 — 요청자가 자기 위험도를 낮춰 적어 보내면 평가가 통째로 무력해진다.
 *
 * userId: 인증된 주체. 비로그인 요청은 평가 대상이 아니므로 여기 들어오지 않는다.
 * method: HTTP 메서드.
 * path: 정규화를 마친 경로. 인코딩·경로 파라미터·연속 슬래시가 이미 펴져 있다.
 * pathClass: 경로의 자원 등급.
 * requestedAt: 서버 시각. 요청이 보낸 시각이 아니다.
 */
public record RiskContext(
        Long userId,
        String method,
        String path,
        PathClass pathClass,
        Instant requestedAt
) {
}
