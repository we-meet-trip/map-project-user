package map.project.user.global.risk;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Instant;
import java.util.List;
import map.project.user.global.config.RiskProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * 감사 기록이 임계값 조정에 쓸 수 있는 형태인지 확인한다.
 *
 * 신호 코드만 남기면 "걸렸다" 는 알아도 "얼마나 넘겨서 걸렸는지" 를 모른다.
 * 정상 사용자가 임계를 간신히 넘은 것과 한참 넘긴 것은 임계값을 올릴지 내릴지에
 * 정반대 근거가 되므로, 기록에 관측값과 임계값이 함께 남아야 한다.
 *
 * 기존 감사 테스트는 기록 동작만 보고 기록 내용을 보지 않아, 실제로 남는 문자열을
 * 붙잡아 확인한다.
 */
class RiskAuditSignalDetailTest {

    private final RiskProperties properties = new RiskProperties();
    private final RiskAuditInterceptor interceptor = new RiskAuditInterceptor(properties);

    private ch.qos.logback.classic.Logger logger;
    private ListAppender<ILoggingEvent> appender;
    private Level originalLevel;

    @BeforeEach
    void attachAppender() {
        LoggerContext context = (LoggerContext) LoggerFactory.getILoggerFactory();
        logger = context.getLogger(RiskAuditInterceptor.class);
        appender = new ListAppender<>();
        appender.setContext(context);
        appender.start();
        logger.addAppender(appender);
        // 원래 수준을 기억해 두었다가 되돌린다. 돌려놓지 않으면 이 테스트가
        // 같은 로거를 쓰는 다른 테스트의 출력 조건을 바꿔 버린다.
        originalLevel = logger.getLevel();
        logger.setLevel(Level.INFO);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(appender);
        appender.stop();
        logger.setLevel(originalLevel);
    }

    /** 기록된 한 줄을 완성된 문장으로 돌려준다. */
    private String recordedLine() {
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0).getFormattedMessage();
    }

    private MockHttpServletRequest requestWith(RiskAssessment assessment) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/v1/recommend");
        request.setAttribute(RiskObservationInterceptor.ASSESSMENT_ATTR, assessment);
        request.setAttribute(RiskObservationInterceptor.SUBJECT_ATTR, 42L);
        return request;
    }

    private void record(RiskAssessment assessment) {
        interceptor.afterCompletion(requestWith(assessment), new MockHttpServletResponse(), null, null);
    }

    @Test
    void 발동한_신호는_관측값과_임계값을_함께_남긴다() {
        record(new RiskAssessment(35, RiskLevel.MEDIUM,
                List.of(SignalHit.of(RiskSignalCode.AUTH_FAIL_BURST, 35, 7, 5)),
                List.of(RiskSignalCode.AUTH_FAIL_BURST),
                false, "v1", Instant.now()));

        assertThat(recordedLine()).contains("AUTH_FAIL_BURST(7/5)");
    }

    @Test
    void 임계를_간신히_넘은_경우와_한참_넘긴_경우가_구별된다() {
        // 이 둘이 같은 문자열로 남으면 임계값을 얼마나 조정해야 할지 판단할 수 없다.
        record(new RiskAssessment(30, RiskLevel.MEDIUM,
                List.of(SignalHit.of(RiskSignalCode.COST_PATH_SPIKE, 30, 10, 10)),
                List.of(RiskSignalCode.COST_PATH_SPIKE), false, "v1", Instant.now()));
        String barely = recordedLine();
        appender.list.clear();

        record(new RiskAssessment(30, RiskLevel.MEDIUM,
                List.of(SignalHit.of(RiskSignalCode.COST_PATH_SPIKE, 30, 240, 10)),
                List.of(RiskSignalCode.COST_PATH_SPIKE), false, "v1", Instant.now()));
        String farOver = recordedLine();

        assertThat(barely).contains("COST_PATH_SPIKE(10/10)");
        assertThat(farOver).contains("COST_PATH_SPIKE(240/10)");
        assertThat(barely).isNotEqualTo(farOver);
    }

    @Test
    void 파생_신호는_셀_값이_없어_코드만_남긴다() {
        record(new RiskAssessment(60, RiskLevel.HIGH,
                List.of(SignalHit.of(RiskSignalCode.AUTH_FAIL_BURST, 35, 6, 5),
                        SignalHit.derived(RiskSignalCode.SENSITIVE_AFTER_FAIL, 25)),
                List.of(RiskSignalCode.AUTH_FAIL_BURST, RiskSignalCode.SENSITIVE_AFTER_FAIL),
                false, "v1", Instant.now()));

        String line = recordedLine();
        assertThat(line).contains("AUTH_FAIL_BURST(6/5)");
        assertThat(line).contains("SENSITIVE_AFTER_FAIL");
        assertThat(line).doesNotContain("SENSITIVE_AFTER_FAIL(");
    }

    @Test
    void 신호가_없으면_사유_코드를_남긴다() {
        record(RiskAssessment.none("v1", Instant.now()));

        assertThat(recordedLine()).contains("NO_SIGNAL");
    }

    @Test
    void 평가하지_못한_경우도_사유와_함께_남는다() {
        record(RiskAssessment.unavailable("v1", Instant.now()));

        String line = recordedLine();
        assertThat(line).contains("EVAL_UNAVAILABLE");
        assertThat(line).contains("degraded=true");
    }

    @Test
    void 기록에_민감한_값이_섞이지_않는다() {
        MockHttpServletRequest request = requestWith(new RiskAssessment(35, RiskLevel.MEDIUM,
                List.of(SignalHit.of(RiskSignalCode.AUTH_FAIL_BURST, 35, 7, 5)),
                List.of(RiskSignalCode.AUTH_FAIL_BURST), false, "v1", Instant.now()));
        request.addHeader("Authorization", "Bearer should-not-be-logged");

        interceptor.afterCompletion(request, new MockHttpServletResponse(), null, null);

        assertThat(recordedLine()).doesNotContain("should-not-be-logged", "Bearer");
    }
}
