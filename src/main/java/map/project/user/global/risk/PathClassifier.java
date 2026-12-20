package map.project.user.global.risk;

import jakarta.servlet.http.HttpServletRequest;
import map.project.user.global.config.RiskProperties;
import org.springframework.stereotype.Component;
import org.springframework.web.util.UrlPathHelper;

/**
 * PathClassifier — 요청 경로를 한 모양으로 펴고 자원 등급을 매긴다
 *
 * 원시 URI 를 그대로 접두사와 맞추면 같은 처리기로 가는 요청이 다른 등급을 받는다.
 * 퍼센트 인코딩(/%72ecommend), 세미콜론 뒤 경로 파라미터, 이어진 슬래시가 모두
 * 그 통로다. 기존 RateLimitFilter 가 쓰는 것과 같은 방식으로 먼저 편다.
 */
@Component
public class PathClassifier {

    private final RiskProperties properties;

    public PathClassifier(RiskProperties properties) {
        this.properties = properties;
    }

    /** 요청에서 비교에 쓸 경로를 뽑는다. */
    public String normalize(HttpServletRequest request) {
        return UrlPathHelper.defaultInstance
                .getPathWithinApplication(request)
                .replaceAll("/{2,}", "/");
    }

    /**
     * 정규화를 마친 요청의 자원 등급.
     *
     * 경로만으로는 등급이 갈리지 않는다. 추천 접수(POST)는 모델을 돌려 쿼터를
     * 쓰지만 결과 조회(GET)는 이미 만들어 둔 것을 읽기만 한다. 조회까지 고비용으로
     * 세면 Retry-After 에 맞춰 3초마다 확인하는 정상 사용자가 1분 안에 임계에 닿는다.
     */
    public PathClass classify(String method, String normalizedPath) {
        if (normalizedPath == null) {
            return PathClass.EXCLUDED;
        }
        if (matchesAny(normalizedPath, properties.getPaths().getExcluded())) {
            return PathClass.EXCLUDED;
        }
        if (matchesAny(normalizedPath, properties.getPaths().getCost()) && consumesResource(method)) {
            return PathClass.COST;
        }
        return PathClass.GENERAL;
    }

    /** 호출이 외부 자원을 실제로 쓰는 메서드인가. */
    private boolean consumesResource(String method) {
        java.util.List<String> costMethods = properties.getPaths().getCostMethods();
        if (costMethods == null || costMethods.isEmpty()) {
            return true;
        }
        if (method == null) {
            return false;
        }
        for (String allowed : costMethods) {
            if (allowed != null && allowed.equalsIgnoreCase(method)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 접두사로 맞추되 경계를 본다.
     *
     * 단순 startsWith 면 /api/v1/tripadvisor 처럼 이름이 이어지는 다른 경로까지
     * 같은 등급으로 빨려 들어간다.
     */
    private static boolean matchesAny(String path, java.util.List<String> prefixes) {
        if (prefixes == null) {
            return false;
        }
        for (String prefix : prefixes) {
            if (prefix == null || prefix.isBlank()) {
                continue;
            }
            if (path.equals(prefix) || path.startsWith(prefix + "/")) {
                return true;
            }
        }
        return false;
    }
}
