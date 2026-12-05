package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.github.dockerjava.api.DockerClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DockerSandboxRunnerTest {

  @Test
  void requestTimeoutAtSweeperBound_isRejectedBeforeAnyDockerCall() throws IOException {
    var properties =
        new SandboxProperties(
            "unix:///nonexistent-emitkit/docker.sock",
            "runsc",
            4,
            Duration.ofSeconds(180),
            "emitkit/toolchain:1",
            "/usr/local/bin/check.sh");
    var req = new SandboxRequest("emitkit/toolchain:1", Path.of("in.tar"), Duration.ofMinutes(9));
    try (DockerClient docker =
        SandboxConfig.newDockerClient("unix:///nonexistent-emitkit/docker.sock")) {
      var runner = new DockerSandboxRunner(docker, properties);

      assertThatThrownBy(() -> runner.run(req, new CancellationToken()))
          .isInstanceOf(IllegalArgumentException.class)
          .hasMessageContaining("sandbox timeout must be under");
    }
  }

  @Test
  void snapshotReportsUsedTotalAndWaitingFromThePermits(@TempDir Path dir) throws Exception {
    var properties =
        new SandboxProperties(
            "unix:///unused", "runc", 2, Duration.ofSeconds(180), "img", "/check.sh");
    Path input = Files.writeString(dir.resolve("in.tar"), "x");
    var req = new SandboxRequest("img", input, null);
    // Runs that get a permit block in createContainerCmd, so they hold it until released.
    CountDownLatch holding = new CountDownLatch(2);
    CountDownLatch release = new CountDownLatch(1);
    DockerClient docker = mock(DockerClient.class);
    when(docker.createContainerCmd(anyString()))
        .thenAnswer(call -> {
          holding.countDown();
          release.await();
          throw new IllegalStateException("released without a container");
        });
    var runner = new DockerSandboxRunner(docker, properties);
    ExecutorService pool = Executors.newFixedThreadPool(3);
    try {
      assertThat(runner.snapshot()).isEqualTo(new SandboxSlotSnapshot(0, 2, 0));

      pool.submit(() -> runner.run(req, new CancellationToken()));
      pool.submit(() -> runner.run(req, new CancellationToken()));
      assertThat(holding.await(5, TimeUnit.SECONDS)).isTrue();
      pool.submit(() -> runner.run(req, new CancellationToken()));

      await().atMost(5, TimeUnit.SECONDS).until(() -> runner.snapshot().waiting() == 1);
      assertThat(runner.snapshot()).isEqualTo(new SandboxSlotSnapshot(2, 2, 1));
    } finally {
      release.countDown();
      pool.shutdownNow();
      pool.awaitTermination(5, TimeUnit.SECONDS);
    }
  }
}
