package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import map.project.user.global.config.RiskProperties;
import map.project.user.global.exception.CustomException;
import map.project.user.global.exception.ErrorCode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * 권한 거부(403)를 실제로 세는지 확인한다.
 *
 * 세는 자리가 afterCompletion 이고, 그때 보는 값은 response.getStatus() 다. 403 을
 * 직접 쓴 것이 아니라 예외 처리기가 뒤늦게 정한 경우에도 그 값이 반영되는지는
 * 코드를 읽어서는 알 수 없다. 반영되지 않으면 이 신호는 영원히 발동하지 않는다.
 *
 * 그래서 처리기와 전역 예외 처리기를 실제로 태워 확인한다.
 */
class RiskForbiddenCountingTest {

    private static final Long USER = 11L;

    private final RiskProperties properties = new RiskProperties();
    private final RiskCounters counters = mock(RiskCounters.class);
    private final RiskSubjectResolver subjectResolver = mock(RiskSubjectResolver.class);
    private final PathClassifier classifier = new PathClassifier(properties);
    private final RiskEngine engine = new RiskEngine(properties, counters);

    private final List<String> incremented = new ArrayList<>();
    private MockMvc mvc;

    @RestController
    static class StubController {
        @GetMapping("/api/v1/places")
        String ok() {
            return "ok";
        }

        @GetMapping("/api/v1/reviews")
        String forbidden() {
            throw new CustomException(ErrorCode.RECOMMEND_NOT_OWNER);
        }
    }

    /** 운영 코드와 같은 모양 — 예외를 받아 상태를 뒤늦게 정한다. */
    @RestControllerAdvice
    static class StubAdvice {
        @ExceptionHandler(CustomException.class)
        ResponseEntity<String> handle(CustomException e) {
            return ResponseEntity.status(e.getErrorCode().getHttpStatus()).body("denied");
        }
    }

    @BeforeEach
    void setUp() {
        when(counters.readAll(anyList())).thenReturn(Optional.of(Map.of()));
        when(counters.increment(any(), any())).thenAnswer(call -> {
            incremented.add(call.getArgument(0));
            return Optional.of(1L);
        });
        RiskObservationInterceptor interceptor = new RiskObservationInterceptor(
                properties, classifier, counters, engine, subjectResolver);
        mvc = MockMvcBuilders.standaloneSetup(new StubController())
                .setControllerAdvice(new StubAdvice())
                .addInterceptors(interceptor)
                .build();
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(USER, null, List.of()));
    }

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 예외_처리기가_정한_403_도_권한_거부로_센다() throws Exception {
        mvc.perform(get("/api/v1/reviews")).andReturn();

        assertThat(incremented).contains(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER));
    }

    @Test
    void 정상_응답에는_권한_거부를_세지_않는다() throws Exception {
        mvc.perform(get("/api/v1/places")).andReturn();

        assertThat(incremented).doesNotContain(RiskCounters.key(RiskEngine.COUNTER_FORBIDDEN, USER));
        assertThat(incremented).contains(RiskCounters.key(RiskEngine.COUNTER_REQUEST, USER));
    }
}
