package map.project.user.global.risk;

import map.project.user.global.config.RiskProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 거절된 토큰 집계 필터를 세운다.
 *
 * SecurityConfig 가 위험 모듈의 구성요소들을 직접 알지 않도록 여기서 조립해
 * 넘긴다. SecurityConfig 는 이 필터 하나만, 그것도 있으면 쓰는 식으로 받는다.
 */
@Configuration
public class RiskAuthFailureFilterConfiguration {

    @Bean
    RiskAuthFailureFilter riskAuthFailureFilter(RiskProperties properties,
                                                PathClassifier classifier,
                                                RiskCounters counters,
                                                RiskSubjectResolver subjectResolver) {
        return new RiskAuthFailureFilter(properties, classifier, counters, subjectResolver);
    }

    /**
     * 서블릿 컨테이너에 따로 등록되지 않게 막는다.
     *
     * Filter 타입 빈은 보안 체인과 별개로 컨테이너에도 자동 등록된다. 그대로 두면
     * 한 요청이 두 번 지난다. OncePerRequestFilter 가 중복 실행은 막아 주지만,
     * 자리를 두 곳에 두는 것 자체가 혼란이라 기존 RateLimitFilter 와 같은 방식으로
     * 꺼 둔다.
     */
    @Bean
    FilterRegistrationBean<RiskAuthFailureFilter> riskAuthFailureFilterRegistration(
            RiskAuthFailureFilter filter) {
        FilterRegistrationBean<RiskAuthFailureFilter> bean = new FilterRegistrationBean<>(filter);
        bean.setEnabled(false);
        return bean;
    }
}
