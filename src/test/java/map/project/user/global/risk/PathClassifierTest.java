package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;

import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class PathClassifierTest {

    private final PathClassifier classifier = new PathClassifier(new RiskProperties());

    @Test
    void 고비용_경로는_COST_로_분류된다() {
        assertThat(classifier.classify("POST", "/api/v1/recommend")).isEqualTo(PathClass.COST);
        assertThat(classifier.classify("POST", "/api/v1/trip/generate")).isEqualTo(PathClass.COST);
    }

    @Test
    void 인증_경로는_평가하지_않는다() {
        // RateLimitFilter 가 이미 맡는 구간이라 여기서 또 세면 같은 사건을 두 번 센다.
        assertThat(classifier.classify("POST", "/api/v1/auth/login")).isEqualTo(PathClass.EXCLUDED);
    }

    @Test
    void 나머지는_GENERAL_이다() {
        assertThat(classifier.classify("GET", "/api/v1/places")).isEqualTo(PathClass.GENERAL);
        assertThat(classifier.classify("GET", "/api/v1/weather/now")).isEqualTo(PathClass.GENERAL);
    }

    @Test
    void 이름이_이어지는_다른_경로가_같은_등급으로_빨려들어가지_않는다() {
        // 단순 startsWith 면 /api/v1/tripadvisor 가 고비용으로 잡힌다.
        assertThat(classifier.classify("GET", "/api/v1/tripadvisor")).isEqualTo(PathClass.GENERAL);
        assertThat(classifier.classify("GET", "/api/v1/authority")).isEqualTo(PathClass.GENERAL);
    }

    @Test
    void 표기가_달라도_같은_경로로_펴진다() {
        // 원시 URI 를 그대로 맞추면 인코딩·경로 파라미터·연속 슬래시로 분류를 피해 간다.
        for (String uri : new String[]{
                "/api/v1/recommend",
                "/api/v1/%72ecommend",
                "/api/v1/recommend;jsessionid=abc",
                "//api/v1/recommend"}) {
            MockHttpServletRequest request = new MockHttpServletRequest("POST", uri);
            assertThat(classifier.classify(request.getMethod(), classifier.normalize(request)))
                    .as(uri)
                    .isEqualTo(PathClass.COST);
        }
    }

    @Test
    void 경로가_없으면_평가하지_않는다() {
        assertThat(classifier.classify("POST", null)).isEqualTo(PathClass.EXCLUDED);
    }
}
