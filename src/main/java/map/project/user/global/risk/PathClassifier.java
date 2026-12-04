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

    /** 정규화를 마친 경로의 자원 등급. */
    public PathClass classify(String normalizedPath) {
        if (normalizedPath == null) {
            return PathClass.EXCLUDED;
        }
        if (matchesAny(normalizedPath, properties.getPaths().getExcluded())) {
            return PathClass.EXCLUDED;
        }
        if (matchesAny(normalizedPath, properties.getPaths().getCost())) {
            return PathClass.COST;
        }
        return PathClass.GENERAL;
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
