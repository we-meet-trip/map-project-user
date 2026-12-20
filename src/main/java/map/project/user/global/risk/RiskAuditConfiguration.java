package map.project.user.global.risk;

import map.project.user.global.config.RiskProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * RiskAuditConfiguration — 감사 인터셉터를 평가·집행보다 앞(order -1)에 등록한다
 *
 * order -1: RiskAuditInterceptor       (역할 C — 기록)
 * order  1: RiskObservationInterceptor (역할 A — 평가)
 * order  2: RiskEnforcementInterceptor (역할 B — 집행)
 *
 * 기록은 afterCompletion 에서 하지만 등록은 맨 앞에 둔다. Spring 은 어떤
 * 인터셉터의 preHandle 이 false 를 돌려주면, 그 앞에서 preHandle 을 이미 통과한
 * 인터셉터의 afterCompletion 만 부른다. 기록을 집행 뒤(order 3)에 두면 집행이
 * THROTTLE·BLOCK 으로 요청을 멈출 때 기록의 afterCompletion 이 불리지 않아,
 * 정작 남겨야 할 제한·차단 판정이 빠진다.
 *
 * afterCompletion 은 order 역순으로 불리므로 맨 앞의 기록이 가장 마지막에 불리고,
 * 그때는 평가 결과와 집행 결과가 모두 요청 속성에 담겨 있다.
 */
@Configuration
public class RiskAuditConfiguration {

    static final int ORDER = -1;

    @Bean
    WebMvcConfigurer riskAudit(RiskProperties properties) {
        RiskAuditInterceptor interceptor = new RiskAuditInterceptor(properties);
        return new WebMvcConfigurer() {
            @Override
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor)
                        .addPathPatterns("/api/v1/**")
                        .order(ORDER);
            }
        };
    }
}
