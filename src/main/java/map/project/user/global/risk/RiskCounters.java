package map.project.user.global.risk;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * RiskCounters — 주체별 사건 수를 세는 카운터
 *
 * 키 수명을 관찰 구간과 같게 두어, 지난 사건이 저절로 빠지게 한다. 따로 감쇠
 * 계산을 두지 않는 이유다.
 *
 * 읽기는 한 번에 모아서 한다. 신호마다 왕복하면 요청당 지연이 신호 수만큼 늘고,
 * 그 비용이 평가로 얻는 것보다 커진다.
 *
 * 저장소에 닿지 못하면 숫자를 지어내지 않고 "읽지 못했다" 를 그대로 올린다.
 * 0 으로 때우면 공격 중인 요청이 깨끗한 요청과 구별되지 않는다.
 */
@Slf4j
@Component
public class RiskCounters {

    /** 키 접두사. 기존 rate-limit 카운터와 섞이지 않게 구분한다. */
    public static final String PREFIX = "risk:";

    // INCR 와 EXPIRE 사이가 벌어지면 수명 없는 키가 남는다. 한 번에 처리한다.
    private static final DefaultRedisScript<Long> INCREMENT;
    private static final DefaultRedisScript<Long> DECREMENT;

    static {
        INCREMENT = new DefaultRedisScript<>();
        INCREMENT.setScriptText(
                "local c = redis.call('INCR', KEYS[1])\n"
                        + "if c == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end\n"
                        + "return c");
        INCREMENT.setResultType(Long.class);

        // 되돌리기. 키가 있을 때만 줄인다.
        //
        // 그냥 DECR 하면 이미 만료된 창에 -1 짜리 키를 새로 만들고, 그 키에는
        // 만료가 걸려 있지 않아 영영 남는다. 다음 창의 첫 요청은 INCR 로 0 이
        // 되어 EXPIRE 분기(c == 1)도 타지 않는다.
        DECREMENT = new DefaultRedisScript<>();
        DECREMENT.setScriptText(
                "if redis.call('EXISTS', KEYS[1]) == 1 then\n"
                        + "  return redis.call('DECR', KEYS[1])\n"
                        + "end\n"
                        + "return 0");
        DECREMENT.setResultType(Long.class);
    }

    private final StringRedisTemplate redis;

    public RiskCounters(@Qualifier("countersRedisTemplate") StringRedisTemplate redis) {
        this.redis = redis;
    }

    /**
     * 카운터 열쇠.
     *
     * 주체가 없으면 만들지 않는다. null 을 그대로 이어 붙이면 "risk:cost:null" 이
     * 되어 주인 없는 요청 전부가 한 칸을 함께 쓰게 된다. 그러면 남이 올려 둔 수에
     * 걸려 멀쩡한 요청이 위험으로 보인다.
     */
    public static String key(String name, Long userId) {
        if (userId == null) {
            throw new IllegalArgumentException("risk counter key requires a subject");
        }
        return PREFIX + name + ":" + userId;
    }

    /**
     * 한 칸 올리고 올린 뒤의 값을 돌려준다.
     *
     * @return 올린 뒤의 값. 저장소에 닿지 못하면 비어 있다.
     */
    /**
     * 올려 둔 수를 되돌린다.
     *
     * 세는 자리가 집행보다 앞이라, 제한·차단된 시도까지 창에 쌓인다. 그대로 두면
     * 한 번 걸린 사용자가 재시도만으로 창을 계속 채워 스스로 풀려날 수 없다.
     * 제한된 요청은 자원을 쓰지 않았으므로 되돌린다.
     */
    public Optional<Long> decrement(String key) {
        try {
            return Optional.ofNullable(redis.execute(DECREMENT, List.of(key)));
        } catch (Exception e) {
            log.warn("risk counter decrement failed key={} cause={}", key, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    public Optional<Long> increment(String key, Duration window) {
        try {
            Long count = redis.execute(INCREMENT, List.of(key),
                    String.valueOf(window.getSeconds()));
            return Optional.ofNullable(count);
        } catch (Exception e) {
            log.warn("risk counter increment failed key={} cause={}", key, e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * 여러 키를 한 번에 읽는다.
     *
     * @return 키마다 현재 값. 없는 키는 0. 저장소에 닿지 못하면 비어 있다.
     */
    public Optional<Map<String, Long>> readAll(List<String> keys) {
        try {
            List<String> values = redis.opsForValue().multiGet(keys);
            Map<String, Long> result = new LinkedHashMap<>();
            for (int i = 0; i < keys.size(); i++) {
                String raw = (values == null || i >= values.size()) ? null : values.get(i);
                result.put(keys.get(i), parse(raw));
            }
            return Optional.of(result);
        } catch (Exception e) {
            log.warn("risk counter read failed cause={}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /** 값이 없거나 숫자가 아니면 0 으로 본다 — 키 자체가 없는 상태와 같다. */
    private static long parse(String raw) {
        if (raw == null) {
            return 0L;
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException e) {
            return 0L;
        }
    }
}
