package dev.emitkit.worker.publish;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.rabbitmq.client.Channel;
import dev.emitkit.common.error.ErrorCode;
import dev.emitkit.common.error.TransientException;
import dev.emitkit.common.messaging.PublishJob;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.CancellationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;

class PublishJobListenerTest {

  private static final PublishJob JOB = new PublishJob("job1", 1);
  private static final String SECRET = "npm_T0K3N_UNIQUE_9f2c1e";

  private final PublishJobRunner runner = mock(PublishJobRunner.class);
  private final PublishRetryRouter router = mock(PublishRetryRouter.class);
  private final Channel channel = mock(Channel.class);
  private final PublishJobListener listener = new PublishJobListener(runner, router, Duration.ZERO);
  private final ListAppender<ILoggingEvent> logs = new ListAppender<>();
  private final Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
  private Level savedLevel;

  @BeforeEach
  void attach() {
    savedLevel = root.getLevel();
    root.setLevel(Level.TRACE);
    logs.start();
    root.addAppender(logs);
  }

  @AfterEach
  void detach() {
    root.detachAppender(logs);
    logs.stop();
    root.setLevel(savedLevel);
  }

  @Test
  void ackAfterSuccess() throws Exception {
    listener.onJob(JOB, channel, 7L, false);

    verify(runner).run("job1", 1, false);
    verify(channel).basicAck(7L, false);
    verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
  }

  @Test
  void ackAfterRoutedTransientFailure() throws Exception {
    var failure = new TransientException(ErrorCode.INTERNAL, "retry me", Map.of(), null);
    doThrow(failure).when(runner).run("job1", 1, true);

    listener.onJob(JOB, channel, 7L, true);

    verify(router).route(JOB, failure);
    verify(channel).basicAck(7L, false);
    verify(channel, never()).basicNack(anyLong(), anyBoolean(), anyBoolean());
  }

  @Test
  void routedTransientFailure_logsTheWrapperMessage() throws Exception {
    String wrapper = "publish job job1 failed transiently (SandboxInfraException/IOException)";
    doThrow(new TransientException(ErrorCode.INTERNAL, wrapper, Map.of(), null))
        .when(runner)
        .run("job1", 1, false);

    listener.onJob(JOB, channel, 7L, false);

    assertThat(logs.list).anyMatch(e -> e.getFormattedMessage().contains(wrapper));
  }

  @Test
  void nackWithRequeue_onUnexpectedException() throws Exception {
    doThrow(new IllegalStateException("db is gone"))
        .when(runner)
        .run(anyString(), anyInt(), anyBoolean());

    listener.onJob(JOB, channel, 7L, false);

    verify(channel).basicNack(7L, false, true);
    verify(channel, never()).basicAck(anyLong(), anyBoolean());
    verify(router, never()).route(any(), any());
  }

  @Test
  void nackWithRequeue_onCancellation() throws Exception {
    doThrow(new CancellationException("shutdown"))
        .when(runner)
        .run(anyString(), anyInt(), anyBoolean());

    listener.onJob(JOB, channel, 7L, false);

    verify(channel).basicNack(7L, false, true);
    verify(channel, never()).basicAck(anyLong(), anyBoolean());
  }

  @Test
  void logsClassNameAndJobId_noMessageNoThrowable_andOnlyJobIdInMdc() throws Exception {
    doThrow(new IllegalStateException(SECRET))
        .when(runner)
        .run(anyString(), anyInt(), anyBoolean());

    listener.onJob(JOB, channel, 7L, false);

    assertThat(logs.list).isNotEmpty();
    assertThat(logs.list).anyMatch(e -> e.getFormattedMessage().contains("IllegalStateException"));
    assertThat(logs.list).anyMatch(e -> e.getFormattedMessage().contains("job1"));
    for (ILoggingEvent event : logs.list) {
      assertThat(event.getThrowableProxy()).isNull();
      assertThat(event.getMDCPropertyMap().keySet()).isSubsetOf("jobId");
    }
    SecretLogs.assertNoSecret(logs.list, SECRET);
  }
}
