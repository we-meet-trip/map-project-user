package map.project.user.global.risk;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtParser;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.http.HttpServletRequest;
import java.security.KeyPair;
import java.security.interfaces.RSAPublicKey;
import java.util.Optional;
import org.springframework.stereotype.Component;

/**
 * RiskSubjectResolver — 거절된 토큰에서 "누구였는지" 만 읽어 낸다
 *
 * 토큰이 거절되면 SecurityContext 가 비어 주체를 알 수 없다. 그러면 반복 실패를
 * 사용자별로 셀 수 없고, 남는 기준은 주소뿐인데 주소 기준 제한은 관문이 이미 맡고
 * 있다. 그래서 셀 때만 쓰려고 주체를 따로 읽는다.
 *
 * <b>이것은 인증이 아니다.</b> 여기서 읽은 값으로 권한을 주지 않는다. 오직 카운터
 * 열쇠를 만드는 데만 쓴다. 인증 판단은 JwtAuthenticationFilter 가 이미 끝냈고,
 * 그 결정을 뒤집지 않는다.
 *
 * 서명이 깨진 토큰은 주체를 믿을 수 없으므로 비워서 돌려준다. 만료된 토큰은
 * 서명 검증을 통과한 뒤 기한만 지난 것이라 주체를 믿을 수 있다.
 */
@Component
public class RiskSubjectResolver {

    private static final String AUTHORIZATION = "Authorization";
    private static final String BEARER_PREFIX = "Bearer ";

    private final JwtParser parser;

    public RiskSubjectResolver(KeyPair jwtKeyPair) {
        this.parser = Jwts.parser()
                .verifyWith((RSAPublicKey) jwtKeyPair.getPublic())
                .build();
    }

    /**
     * 요청이 들고 온 토큰의 주체.
     *
     * @return 서명이 유효한 토큰의 사용자 식별자. 위조·훼손이거나 형식이 맞지
     *         않으면 비어 있다.
     */
    public Optional<Long> resolve(HttpServletRequest request) {
        String header = request.getHeader(AUTHORIZATION);
        if (header == null || !header.startsWith(BEARER_PREFIX)) {
            return Optional.empty();
        }
        String token = header.substring(BEARER_PREFIX.length());

        Claims claims;
        try {
            claims = parser.parseSignedClaims(token).getPayload();
        } catch (ExpiredJwtException e) {
            // 서명은 통과했고 기한만 지났다 — 주체는 믿을 수 있다.
            claims = e.getClaims();
        } catch (Exception e) {
            return Optional.empty();
        }
        if (claims == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(Long.parseLong(claims.getSubject()));
        } catch (NumberFormatException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
