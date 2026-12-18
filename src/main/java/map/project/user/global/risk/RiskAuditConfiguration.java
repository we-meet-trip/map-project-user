package map.project.user.global.risk;

import map.project.user.global.config.RiskProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * RiskAuditConfiguration — 감사 인터셉터를 order 3 으로 등록한다
 *
 * order 1: RiskObservationInterceptor (역할 A — 평가)
 * order 2: RiskEnforcementInterceptor (역할 B — 집행)
 * order 3: RiskAuditInterceptor       (역할 C — 기록)
 *
 * afterCompletion 은 order 역순으로 불리므로 집행 결과가 속성에 담긴 뒤
 * 이 인터셉터가 읽는다.
 */
@Configuration
public class RiskAuditConfiguration {

    static final int ORDER = 3;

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
