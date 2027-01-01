package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.entry;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CopyArchiveToContainerCmd;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.RemoveContainerCmd;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

class DockerSandboxRunnerTest {

  private static final String IMAGE = "emitkit/toolchain:1";
  private static final SandboxProperties PROPERTIES =
      new SandboxProperties(
          "unix:///nonexistent-emitkit/docker.sock",
          "runsc",
          4,
          Duration.ofSeconds(180),
          IMAGE,
          "/usr/local/bin/check.sh");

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
  void checkProfile_createCommandUnchanged() {
    var docker = mock(DockerClient.class);
    var cmd = stubCreate(docker);

    new DockerSandboxRunner(docker, PROPERTIES).create(IMAGE, ContainerProfile.check(PROPERTIES));

    verify(cmd).withUser("10001");
    verify(cmd)
        .withEntrypoint(
            "/bin/sh",
            "-c",
            "cp /io/in.tar /work/in.tar && /usr/local/bin/check.sh; rc=$?; "
                + "cp /work/out.tar /work/report.json /io/out/ 2>/dev/null; exit $rc");
    verify(cmd)
        .withLabels(
            argThat(l -> "true".equals(l.get("emitkit.sandbox")) && l.containsKey("emitkit.run")));
    verify(cmd, never()).withEnv(anyList());
    verify(cmd, never()).withStdinOpen(anyBoolean());
    verify(cmd, never()).withStdInOnce(anyBoolean());
    var host = hostConfig(cmd);
    assertThat(host.getRuntime()).isEqualTo("runsc");
    assertThat(host.getNetworkMode()).isEqualTo("none");
    assertThat(host.getReadonlyRootfs()).isTrue();
    assertThat(host.getTmpFs()).containsOnly(entry("/work", "rw,exec,size=512m,uid=10001"));
    assertThat(host.getNanoCPUs()).isEqualTo(1_000_000_000L);
    assertThat(host.getMemory()).isEqualTo(1L << 30);
    assertThat(host.getMemorySwap()).isEqualTo(1L << 30);
    assertThat(host.getPidsLimit()).isEqualTo(256L);
    assertThat(host.getCapDrop()).containsExactly(Capability.ALL);
    assertThat(host.getSecurityOpts()).containsExactly("no-new-privileges");
  }

  @Test
  void customProfile_networkEnvTmpfsAndStdinApplied() {
    var docker = mock(DockerClient.class);
    var cmd = stubCreate(docker);
    var profile =
        new ContainerProfile(
            "publish-net",
            Map.of("/run/publish", "rw,noexec,nosuid,nodev,size=1m,uid=10001,gid=10001,mode=0700"),
            List.of("HTTPS_PROXY=http://proxy:3128"),
            true,
            "true");

    new DockerSandboxRunner(docker, PROPERTIES, profile).create(IMAGE, profile);

    verify(cmd).withUser("10001");
    verify(cmd).withEnv(List.of("HTTPS_PROXY=http://proxy:3128"));
    verify(cmd).withStdinOpen(true);
    verify(cmd).withStdInOnce(true);
    var host = hostConfig(cmd);
    assertThat(host.getNetworkMode()).isEqualTo("publish-net");
    assertThat(host.getTmpFs())
        .containsOnly(
            entry("/run/publish", "rw,noexec,nosuid,nodev,size=1m,uid=10001,gid=10001,mode=0700"));
    assertThat(host.getReadonlyRootfs()).isTrue();
    assertThat(host.getCapDrop()).containsExactly(Capability.ALL);
  }

  @Test
  void customProfile_stillRemovesContainerOnFailure(@TempDir Path tmp) throws IOException {
    var docker = mock(DockerClient.class);
    stubCreate(docker);
    var copy = mock(CopyArchiveToContainerCmd.class, RETURNS_SELF);
    doThrow(new DockerException("copy failed", 500)).when(copy).exec();
    when(docker.copyArchiveToContainerCmd("c1")).thenReturn(copy);
    var remove = mock(RemoveContainerCmd.class, RETURNS_SELF);
    when(docker.removeContainerCmd("c1")).thenReturn(remove);
    var input = tmp.resolve("in.tar");
    Files.write(input, new byte[0]);
    var profile =
        new ContainerProfile("publish-net", Map.of("/work", "rw"), List.of(), false, "true");
    var req = new SandboxRequest(IMAGE, input, Duration.ofSeconds(10));
    var runner = new DockerSandboxRunner(docker, PROPERTIES, profile);

    assertThatThrownBy(() -> runner.run(req, new CancellationToken()))
        .isInstanceOf(SandboxInfraException.class);
    verify(remove).withForce(true);
    verify(remove).withRemoveVolumes(true);
    verify(remove).exec();
  }

  /** A create command that records its configuration and returns container id "c1". */
  private static CreateContainerCmd stubCreate(DockerClient docker) {
    var cmd = mock(CreateContainerCmd.class, RETURNS_SELF);
    var created = mock(CreateContainerResponse.class);
    when(created.getId()).thenReturn("c1");
    when(cmd.exec()).thenReturn(created);
    when(docker.createContainerCmd(anyString())).thenReturn(cmd);
    return cmd;
  }

  private static HostConfig hostConfig(CreateContainerCmd cmd) {
    var host = ArgumentCaptor.forClass(HostConfig.class);
    verify(cmd).withHostConfig(host.capture());
    return host.getValue();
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
