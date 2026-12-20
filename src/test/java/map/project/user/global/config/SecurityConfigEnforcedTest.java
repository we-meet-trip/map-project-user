package map.project.user.global.config;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Optional;
import map.project.user.global.exception.CustomException;
import map.project.user.global.exception.ErrorCode;
import map.project.user.global.jwt.JwtService;
import map.project.user.global.ratelimit.ClientIpResolver;
import map.project.user.global.ratelimit.RateLimitFilter;
import map.project.user.global.ratelimit.RateLimitService;
import map.project.user.global.risk.PathClassifier;
import map.project.user.global.risk.RiskAuthFailureFilterConfiguration;
import map.project.user.global.risk.RiskCounters;
import map.project.user.global.risk.RiskSubjectResolver;
import map.project.user.global.security.JwtAuthenticationFilter;
import map.project.user.recommend.RecommendController;
import map.project.user.recommend.RecommendService;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * SecurityConfigEnforcedTest — auth.enforced=true 인가 시행 동작 검증
 *
 * - 토큰/인증 없이 보호 엔드포인트 접근 → 401.
 * - 인증 principal 이 존재하면 통과.
 * - 인증 공개 엔드포인트(/api/v1/auth/login)는 시행 상태에서도 공개.
 * 실제 SecurityConfig 필터 체인과 실 JWT/RateLimit 필터를 사용한다.
 */
@WebMvcTest(RecommendController.class)
@Import({SecurityConfig.class, JwtAuthenticationFilter.class,
        RateLimitFilter.class, ClientIpResolver.class, CorsProperties.class,
        RiskProperties.class, PathClassifier.class,
        RiskAuthFailureFilterConfiguration.class})
@TestPropertySource(properties = "auth.enforced=true")
@DisplayName("SecurityConfig 인가 시행(플래그 on) 테스트")
class SecurityConfigEnforcedTest {

    @Autowired private MockMvc mockMvc;

    @MockitoBean private JwtService jwtService;
    @MockitoBean private RateLimitService rateLimitService;
    @MockitoBean private RecommendService recommendService;
    @MockitoBean private RiskCounters riskCounters;
    @MockitoBean private RiskSubjectResolver riskSubjectResolver;

    @BeforeEach
    void setUp() {
        when(recommendService.findDraft(anyString())).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("토큰 없이 보호 엔드포인트 접근 → 401")
    void protectedEndpointWithoutTokenReturns401() throws Exception {
        mockMvc.perform(get("/api/v1/recommend/job-1"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("인증 principal 존재 시 보호 엔드포인트 통과")
    void protectedEndpointWithAuthenticationPasses() throws Exception {
        // draft 미존재 → 202 Accepted. 인증이 있으면 인가를 통과함을 증명.
        mockMvc.perform(get("/api/v1/recommend/job-1")
                        .with(authentication(new UsernamePasswordAuthenticationToken(
                                1L, null, List.of()))))
                .andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("인증 공개 엔드포인트(/api/v1/auth/login)는 시행 상태에서도 401 아님")
    void authLoginStillPermitted() throws Exception {
        // 레이트리밋 필터가 login 라우트를 매칭하므로 통과하도록 스텁.
        when(rateLimitService.isAllowed(anyString(), anyInt(), any())).thenReturn(true);

        // 본 슬라이스에는 AuthController 핸들러가 없어 요청은 401 이 아닌 다른 코드로
        // 끝나지만(핸들러 부재), 핵심은 인가 계층이 401 로 막지 않고 통과시킨다는 점이다.
        mockMvc.perform(post("/api/v1/auth/login"))
                .andExpect(result -> org.assertj.core.api.Assertions
                        .assertThat(result.getResponse().getStatus())
                        .as("auth/login must not be blocked by 401 under enforcement")
                        .isNotEqualTo(401));
    }

    // ── 거절된 토큰 집계가 인가보다 앞에 서는지 ────────────────────────

    @Test
    @DisplayName("auth.enforced=true 로 401 이 나도 거절된 토큰은 세어진다")
    void 인가가_먼저_막아도_거절된_토큰은_세어진다() throws Exception {
        // 역할 C 가 찾은 문제. 전에는 인터셉터 afterCompletion 에서 셌는데,
        // 인가가 401 을 주면 디스패처까지 오지 않아 집계가 통째로 돌지 않았다.
        // 필터를 JWT 필터 바로 뒤로 옮겨 인가보다 앞에 세운 뒤의 기대값이다.
        when(jwtService.validateAccessToken(anyString()))
                .thenThrow(new CustomException(ErrorCode.EXPIRED_TOKEN));
        when(riskSubjectResolver.resolve(any())).thenReturn(Optional.of(7L));
        when(riskCounters.increment(any(), any())).thenReturn(Optional.of(1L));

        mockMvc.perform(post("/api/v1/recommend").header("Authorization", "Bearer stale"))
                .andExpect(status().isUnauthorized());

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(riskCounters).increment(key.capture(), any());
        assertThat(key.getValue()).startsWith("risk:").endsWith(":7");
    }
}
