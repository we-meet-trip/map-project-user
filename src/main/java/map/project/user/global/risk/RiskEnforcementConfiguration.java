package map.project.user.global.risk;

import map.project.user.global.config.RiskProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 
 * RiskEnforcementConfiguration
 * 순서는 2로 한다.
 */
@Configuration
public class RiskEnforcementConfiguration {
    static final int ORDER = 2;

    @Bean
    WebMvcConfigurer riskEnforcement(PathClassifier classifier){
        RiskEnforcementInterceptor interceptor = new RiskEnforcementInterceptor(classifier, new RiskEnforcementPolicy());

        return new WebMvcConfigurer() {
            @Override 
            public void addInterceptors(InterceptorRegistry registry) {
                registry.addInterceptor(interceptor).addPathPatterns("/api/v1/**").order(ORDER);
            }
        };
    }
}
