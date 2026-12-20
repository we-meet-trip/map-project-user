package map.project.user.global.config;

import java.util.List;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * RiskProperties — 위험 평가의 임계·가중치·경로 등급
 *
 * 값을 코드가 아닌 설정에 둔다. 정상 사용자가 잘못 걸리는 사례가 나오면 코드를
 * 고치지 않고 임계만 올려야 하고, 그 조정 내역이 설정 이력으로 남아야 한다.
 *
 * 이 클래스가 global.config 에 있는 이유: UserApplication 의
 * @ConfigurationPropertiesScan 이 그 패키지만 훑는다. global.risk 에 두면
 * 빈으로 등록되지 않는다.
 */
@Getter
@Setter
@ConfigurationProperties(prefix = "risk")
public class RiskProperties {

    /** 꺼 두면 관측도 평가도 하지 않는다. 문제가 생겼을 때 되돌릴 수단. */
    private boolean enabled = true;

    /** 판정에 쓴 설정 판. 기록에 남겨 지난 판정을 재현한다. */
    private String policyVersion = "v1";

    private Level level = new Level();
    private Paths paths = new Paths();

    private Signal authFailBurst      = new Signal(300, 5, 35);
    private Signal forbiddenPathRetry = new Signal(300, 3, 30);
    private Signal costPathSpike      = new Signal(60, 10, 30);
    private Signal requestRateSpike   = new Signal(60, 60, 15);

    /** 실패 신호가 있는 상태에서 고비용 경로에 접근했을 때 더하는 점수. */
    private int sensitiveAfterFailScore = 25;

    /** 점수 상한. 신호가 모두 겹쳐도 이 값을 넘지 않는다. */
    private int maxScore = 100;

    /** 등급 경계. 두 값 사이가 MEDIUM 이고 그 아래가 LOW 다. */
    @Getter
    @Setter
    public static class Level {
        private int mediumFrom = 30;
        private int highFrom   = 60;
    }

    /** 경로 등급. 접두사로 맞춘다. */
    @Getter
    @Setter
    public static class Paths {
        /** 호출 자체가 외부 자원을 소모하는 경로. */
        private List<String> cost = List.of("/api/v1/recommend", "/api/v1/trip");
        /** 평가하지 않는 경로. 인증 경로는 기존 RateLimitFilter 가 맡는다. */
        private List<String> excluded = List.of("/api/v1/auth");
        /**
         * 고비용으로 셀 메서드.
         *
         * 같은 경로라도 결과를 만드는 호출만 자원을 쓴다. 조회는 이미 만들어 둔
         * 것을 읽을 뿐이라 빠진다. 비우면 메서드를 가리지 않는다.
         */
        private List<String> costMethods = List.of("POST", "PUT", "PATCH", "DELETE");
    }

    /**
     * 신호 하나의 정의.
     *
     * windowSeconds: 관찰 구간이자 카운터 수명. 이 값이 시간 감쇠를 대신한다.
     * threshold: 이 횟수 이상이면 발동.
     * score: 발동 시 더하는 점수.
     */
    @Getter
    @Setter
    public static class Signal {
        private int windowSeconds;
        private long threshold;
        private int score;

        public Signal() {
        }

        public Signal(int windowSeconds, long threshold, int score) {
            this.windowSeconds = windowSeconds;
            this.threshold = threshold;
            this.score = score;
        }
    }
}
