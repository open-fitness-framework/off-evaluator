package org.openfitnessframework.off.evaluator.server.logging;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.AsyncAppender;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.LoggerContext;
import ch.qos.logback.classic.joran.JoranConfigurator;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import org.junit.jupiter.api.Test;

/**
 * EC-2: with the production configuration ({@code logback.xml}), a stuck output never holds the
 * thread that logs; lines are dropped instead.
 */
class NonBlockingLogTest {

  @Test
  void ec2AStuckOutputNeverHoldsTheLoggingThread() throws Exception {
    LoggerContext context = new LoggerContext();
    JoranConfigurator configurator = new JoranConfigurator();
    configurator.setContext(context);
    configurator.doConfigure(
        Objects.requireNonNull(getClass().getClassLoader().getResource("logback.xml")));
    Logger root = context.getLogger(Logger.ROOT_LOGGER_NAME);
    AsyncAppender async = (AsyncAppender) root.getAppender("ASYNC");
    assertThat(async.isNeverBlock()).isTrue();
    assertThat(async.getQueueSize()).isEqualTo(8192);

    // the output blocks like a full or closed stdout
    CountDownLatch release = new CountDownLatch(1);
    AppenderBase<ILoggingEvent> stuck =
        new AppenderBase<>() {
          @Override
          protected void append(ILoggingEvent event) {
            try {
              release.await();
            } catch (InterruptedException e) {
              Thread.currentThread().interrupt();
            }
          }
        };
    stuck.setContext(context);
    stuck.start();
    async.detachAppender("CONSOLE");
    async.addAppender(stuck);
    try {
      long start = System.nanoTime();
      org.slf4j.Logger log = context.getLogger("org.openfitnessframework.off.evaluator.Test");
      for (int i = 0; i < 20_000; i++) {
        log.atInfo().setMessage("http.request").addKeyValue("status", 200).log();
      }
      assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    } finally {
      release.countDown();
      context.stop();
    }
  }
}
