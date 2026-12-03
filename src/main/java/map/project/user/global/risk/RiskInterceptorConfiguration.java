package map.project.user.global.risk;

import map.project.user.global.config.RiskProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * RiskInterceptorConfiguration — 관측 인터셉터를 요청 경로에 건다
 *
 * 순서를 1 로 못 박는다. 약관 검사 인터셉터가 순서를 지정하지 않아 기본값 0 에
 * 있으므로, 숫자를 적어 두지 않으면 등록 순서에 따라 앞뒤가 바뀔 수 있다.
 * 약관에서 막힌 요청까지 평가하지 않도록 뒤에 선다.
 *
 * 인터셉터를 빈으로 두지 않고 여기서 만든다 — 빈이면 @WebMvcTest 슬라이스가
 * 끌어가, 웹 계층만 띄우는 기존 테스트들이 위험 평가 설정을 요구하게 된다.
 */
@Configuration
public class RiskInterceptorConfiguration {

    static final int ORDER = 1;

    @Bean
    WebMvcConfigurer riskObservation(RiskProperties properties,
                                     PathClassifier classifier,
                                     RiskCounters counters,
                                     RiskEngine engine,
                                     RiskSubjectResolver subjectResolver) {
        RiskObservationInterceptor interceptor = new RiskObservationInterceptor(
                properties, classifier, counters, engine, subjectResolver);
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
