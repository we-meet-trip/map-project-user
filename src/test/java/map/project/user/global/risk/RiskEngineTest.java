package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.Test;

class RiskEngineTest {

    private static final Long USER = 42L;

    private final RiskProperties properties = new RiskProperties();
    private final RiskCounters counters = mock(RiskCounters.class);
    private final RiskEngine engine = new RiskEngine(properties, counters);

    /** 카운터 네 개의 현재 값을 심는다. */
    private void counts(long authFail, long forbidden, long cost, long request) {
        Map<String, Long> values = new LinkedHashMap<>();
        values.put(RiskCounters.key(RiskEngine.COUNTER_AUTH_FAIL, USER), authFail);
        values.put(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER), forbidden);
        values.put(RiskCounters.key(RiskEngine.COUNTER_COST, USER), cost);
        values.put(RiskCounters.key(RiskEngine.COUNTER_REQUEST, USER), request);
        when(counters.readAll(anyList())).thenReturn(Optional.of(values));
    }

    private RiskAssessment assess(PathClass pathClass) {
        return engine.assess(new RiskContext(USER, "POST", "/api/v1/recommend", pathClass, Instant.now()));
    }

    @Test
    void 신호가_없으면_점수0_LOW_이고_사유는_NO_SIGNAL_이다() {
        counts(0, 0, 0, 0);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isZero();
        assertThat(result.level()).isEqualTo(RiskLevel.LOW);
        assertThat(result.signals()).isEmpty();
        assertThat(result.reasons()).containsExactly(RiskSignalCode.NO_SIGNAL);
        assertThat(result.degraded()).isFalse();
    }

    @Test
    void 일반_요청량만_넘으면_LOW_에_머문다() {
        // 그냥 바쁜 사용자를 위험으로 보지 않는다.
        counts(0, 0, 0, 60);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isEqualTo(15);
        assertThat(result.level()).isEqualTo(RiskLevel.LOW);
        assertThat(result.reasons()).containsExactly(RiskSignalCode.REQUEST_RATE_SPIKE);
    }

    @Test
    void 토큰_거절이_반복되면_MEDIUM_이다() {
        counts(5, 0, 0, 0);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isEqualTo(35);
        assertThat(result.level()).isEqualTo(RiskLevel.MEDIUM);
        assertThat(result.reasons()).containsExactly(RiskSignalCode.AUTH_FAIL_BURST);
    }

    @Test
    void 권한_거부가_반복되면_MEDIUM_이다() {
        counts(0, 3, 0, 0);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isEqualTo(30);
        assertThat(result.level()).isEqualTo(RiskLevel.MEDIUM);
    }

    @Test
    void 고비용_경로_과다_호출만으로도_MEDIUM_이다() {
        counts(0, 0, 10, 0);

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.score()).isEqualTo(30);
        assertThat(result.level()).isEqualTo(RiskLevel.MEDIUM);
    }

    @Test
    void 토큰_거절_뒤_고비용_경로를_부르면_파생_신호가_더해져_HIGH_가_된다() {
        // 모의해킹이 실증한 형태 — 각각으로는 기준에 못 미쳐도 겹치면 의미가 달라진다.
        counts(5, 0, 0, 0);

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.reasons()).containsExactly(
                RiskSignalCode.AUTH_FAIL_BURST, RiskSignalCode.SENSITIVE_AFTER_FAIL);
        assertThat(result.score()).isEqualTo(60);
        assertThat(result.level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void 실패_신호가_없으면_고비용_경로여도_파생_신호가_붙지_않는다() {
        counts(0, 0, 0, 0);

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.reasons()).doesNotContain(RiskSignalCode.SENSITIVE_AFTER_FAIL);
    }

    @Test
    void 토큰_거절과_권한_거부가_겹치면_HIGH_다() {
        counts(5, 3, 0, 0);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isEqualTo(65);
        assertThat(result.level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void 모든_신호가_겹쳐도_상한을_넘지_않는다() {
        counts(99, 99, 99, 99);

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.score()).isEqualTo(properties.getMaxScore());
        assertThat(result.level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void 임계값_바로_아래에서는_발동하지_않는다() {
        counts(4, 2, 9, 59);

        RiskAssessment result = assess(PathClass.GENERAL);

        assertThat(result.score()).isZero();
        assertThat(result.reasons()).containsExactly(RiskSignalCode.NO_SIGNAL);
    }

    @Test
    void 등급_경계값은_위쪽_등급에_든다() {
        assertThat(engine.levelOf(29)).isEqualTo(RiskLevel.LOW);
        assertThat(engine.levelOf(30)).isEqualTo(RiskLevel.MEDIUM);
        assertThat(engine.levelOf(59)).isEqualTo(RiskLevel.MEDIUM);
        assertThat(engine.levelOf(60)).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void 카운터를_읽지_못하면_점수를_지어내지_않고_평가불가로_표시한다() {
        when(counters.readAll(anyList())).thenReturn(Optional.empty());

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.degraded()).isTrue();
        assertThat(result.reasons()).containsExactly(RiskSignalCode.EVAL_UNAVAILABLE);
        assertThat(result.score()).isZero();
        assertThat(result.level()).isEqualTo(RiskLevel.LOW);
    }

    @Test
    void 사유_목록과_신호_목록이_점수_합과_어긋나지_않는다() {
        counts(5, 3, 10, 60);

        RiskAssessment result = assess(PathClass.COST);

        assertThat(result.reasons()).hasSameSizeAs(result.signals());
        int sum = result.signals().stream().mapToInt(SignalHit::score).sum();
        assertThat(result.score()).isEqualTo(Math.min(sum, properties.getMaxScore()));
    }

    @Test
    void 발동한_신호는_관측값과_임계값을_함께_남긴다() {
        counts(7, 0, 0, 0);

        SignalHit hit = assess(PathClass.GENERAL).signals().get(0);

        assertThat(hit.code()).isEqualTo(RiskSignalCode.AUTH_FAIL_BURST);
        assertThat(hit.observed()).isEqualTo(7);
        assertThat(hit.threshold()).isEqualTo(5);
    }

    @Test
    void 주체가_없는_맥락은_평가하지_않는다() {
        // assess 는 집행 담당이 직접 부르는 공개 API 다. 주체 없이 들어오면 억지로
        // 세지 말아야 한다 — 주인 없는 요청들이 한 칸을 함께 쓰면 남이 올려 둔 수에
        // 걸려 멀쩡한 요청이 위험으로 보인다.
        RiskAssessment result = engine.assess(
                new RiskContext(null, "POST", "/api/v1/recommend", PathClass.COST, Instant.now()));

        assertThat(result.degraded()).isTrue();
        assertThat(result.reasons()).containsExactly(RiskSignalCode.EVAL_UNAVAILABLE);
        assertThat(result.score()).isZero();
    }

    @Test
    void 맥락_자체가_없어도_터지지_않는다() {
        RiskAssessment result = engine.assess(null);

        assertThat(result.degraded()).isTrue();
        assertThat(result.reasons()).containsExactly(RiskSignalCode.EVAL_UNAVAILABLE);
    }

    @Test
    void 주체_없는_열쇠는_만들지_않는다() {
        assertThatThrownBy(() -> RiskCounters.key(RiskEngine.COUNTER_COST, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 점수는_언제나_0_과_상한_사이에_있다() {
        for (long n : new long[]{0, 1, 5, 50, 1000}) {
            counts(n, n, n, n);
            int score = assess(PathClass.COST).score();
            assertThat(score).isBetween(0, properties.getMaxScore());
        }
    }
}
