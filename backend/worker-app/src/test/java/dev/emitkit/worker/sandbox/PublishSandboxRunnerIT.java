package dev.emitkit.worker.sandbox;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ContainerNetwork;
import com.github.dockerjava.api.model.LogConfig;
import com.github.dockerjava.core.command.BuildImageResultCallback;
import dev.emitkit.common.id.Ids;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.slf4j.LoggerFactory;

/**
 * Escape and credential suite for {@link PublishSandboxRunner}, run on the daemon named by {@code
 * sandbox.docker-host}. The proxy is the Task 1 compose stack with its e2e overlay, and a busybox
 * httpd on {@code emitkit-publish} stands in for the registry at the alias {@code verdaccio}.
 */
class PublishSandboxRunnerIT {

  private static final String RUNTIME = System.getProperty("sandbox.runtime", "runc");
  private static final String DOCKER_HOST =
      System.getProperty("sandbox.docker-host", "unix:///var/run/docker.sock");
  private static final String TOKEN = "npm_T0ps3cretTokenValue";
  private static final String IMAGE = "emitkit/publish-it:" + Ids.newUlid().toLowerCase();
  private static final String PROJECT = "pubegress-it-" + System.nanoTime();
  private static final String MOCK_NAME = PROJECT + "-mock";
  private static final Path EGRESS =
      Path.of("../../deploy/sandbox/publish-egress").toAbsolutePath().normalize();
  private static final String PROXY = "http://emitkit-publish-proxy:3128";
  private static final String MARKER = "\n[output truncated]";
  private static final int MAX_OUTPUT = 1 << 20;

  private static DockerClient docker;
  private static PublishSandboxRunner runner;

  @TempDir static Path tmp;

  @BeforeAll
  static void startStack() throws Exception {
    assumeTrue(composeAvailable(), "docker compose is not installed");
    docker = SandboxConfig.newDockerClient(DOCKER_HOST);
    assumeTrue(daemonReachable(), "no Docker daemon at " + DOCKER_HOST);
    docker.pullImageCmd("alpine").withTag("3.20").start().awaitCompletion();
    docker.pullImageCmd("busybox").withTag("1.37").start().awaitCompletion();
    buildTestImage();
    compose("up", "-d");
    runMock();
    runner = new PublishSandboxRunner(docker, sandboxProps(), publishProps());
    awaitProxy();
  }

  @AfterAll
  static void stopStack() throws Exception {
    if (docker != null) {
      try {
        docker.removeContainerCmd(MOCK_NAME).withForce(true).exec();
      } catch (NotFoundException e) {
        // The mock never started.
      }
      compose("down", "-v", "--remove-orphans");
      try {
        docker.removeImageCmd(IMAGE).withForce(true).exec();
      } catch (NotFoundException e) {
        // The build failed before tagging.
      }
      docker.close();
    }
  }

  @AfterEach
  void noContainersLeft() {
    noSandboxContainersLeft();
  }

  @Test
  void plainHostOnOverlay_reachableThroughProxy() {
    var result =
        exec("curl -s -o /dev/null -w '%{http_code}' --max-time 15 http://verdaccio:8080/");

    assertThat(result.exitCode()).isZero();
    assertThat(result.output()).isEqualTo("200");
  }

  @Test
  void hostNotOnAllowlist_refusedByProxy() {
    var result = exec("curl -sS --max-time 15 https://example.org/ 2>&1");

    assertThat(result.exitCode()).isNotZero();
    assertThat(result.output()).contains("403");
  }

  @Test
  void noRouteOutsideProxy() {
    var result = exec("curl --noproxy '*' -sS --max-time 10 https://1.1.1.1/ >/dev/null 2>&1");

    assertThat(result.exitCode()).isNotZero();
  }

  @Test
  void javaToolOptionsCarryTheProxy() {
    var result = exec("echo $JAVA_TOOL_OPTIONS");

    assertThat(result.output())
        .contains("-Dhttps.proxyHost=emitkit-publish-proxy -Dhttps.proxyPort=3128")
        .contains("-Dhttp.proxyHost=emitkit-publish-proxy -Dhttp.proxyPort=3128");
  }

  @Test
  void workIsExecutable() {
    var result =
        exec(
            "printf '#!/bin/sh\\necho work-exec-ok\\n' > /work/run.sh"
                + " && chmod +x /work/run.sh && /work/run.sh");

    assertThat(result.exitCode()).isZero();
    assertThat(result.output()).contains("work-exec-ok");
  }

  @Test
  void credentialsFile_readableInsideRun_modeGoRwxCleared() {
    var result = exec("stat -c %a /run/publish/.npmrc; stat -c %a /run/publish");

    assertThat(result.exitCode()).isZero();
    assertThat(result.output()).isEqualTo("600\n700\n");
  }

  @Test
  void credentialsFile_absentAfterRun_noContainerLeft() {
    var result = exec("true");

    assertThat(result.exitCode()).isZero();
    noSandboxContainersLeft();
  }

  @Test
  void credentials_notInContainerConfig() throws Exception {
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<PublishSandboxResult> run = submit(pool, "sleep 5", Duration.ofSeconds(60));
      String id = awaitRunningContainerId();

      InspectContainerResponse inspect = docker.inspectContainerCmd(id).exec();
      var config = inspect.getConfig();
      String dump =
          Arrays.toString(config.getEnv())
              + Arrays.toString(config.getCmd())
              + Arrays.toString(config.getEntrypoint())
              + Arrays.toString(inspect.getHostConfig().getBinds())
              + inspect.getMounts()
              + config.getLabels();
      assertThat(dump).doesNotContain(TOKEN).doesNotContain(base64(TOKEN));
      assertThat(config.getStdinOpen()).isTrue();
      assertThat(config.getStdInOnce()).isTrue();
      // The daemon keeps no log of the output, so none of it reaches the daemon's disk.
      assertThat(inspect.getHostConfig().getLogConfig().getType())
          .isEqualTo(LogConfig.LoggingType.NONE);

      assertThat(run.get(60, TimeUnit.SECONDS).exitCode()).isZero();
    }
  }

  @Test
  void credentials_neverOnHostDisk() throws Exception {
    Path tmpdir = Path.of(System.getProperty("java.io.tmpdir"));
    Set<Path> before = regularFiles(tmpdir);
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      // The command writes the marker after tar has unpacked the credentials. Scanning then, with
      // the container live, sees a temp file that the runner would delete only at the end.
      Future<PublishSandboxResult> run =
          submit(pool, "touch /io/out/live && sleep 3", Duration.ofSeconds(60));
      String id = awaitRunningContainerId();
      awaitContainerFile(id, "/io/out/live");

      // The daemon's /io volume is removed with the container, so read it while the run is live.
      byte[] io;
      try (InputStream in = docker.copyArchiveFromContainerCmd(id, "/io").exec()) {
        io = in.readAllBytes();
      }
      assertThat(latin1(io)).doesNotContain(TOKEN);
      for (Path file : regularFiles(tmpdir)) {
        if (!before.contains(file)) {
          assertThat(latin1(readIfPresent(file))).as("file %s", file).doesNotContain(TOKEN);
        }
      }
      assertThat(run.get(60, TimeUnit.SECONDS).exitCode()).isZero();
    }
  }

  @Test
  void output_redactsSecretValues() {
    var result = exec("cat /run/publish/.npmrc");

    assertThat(result.output()).contains("****").doesNotContain(TOKEN);
  }

  @Test
  void containerRemovedOnNonZeroExit() {
    var result = exec("exit 3");

    assertThat(result.exitCode()).isEqualTo(3);
    assertThat(result.timedOut()).isFalse();
  }

  @Test
  void containerRemovedOnTimeout() {
    long started = System.nanoTime();
    var result = runner.run(request("sleep 600", Duration.ofSeconds(3)), new CancellationToken());

    assertThat(result.timedOut()).isTrue();
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(60));
  }

  @Test
  void containerRemovedOnCancel() throws Exception {
    CancellationToken token = new CancellationToken();
    try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
      Future<PublishSandboxResult> run =
          pool.submit(() -> runner.run(request("sleep 600", Duration.ofSeconds(120)), token));
      awaitRunningContainerId();

      token.cancel();

      assertThatThrownBy(() -> run.get(30, TimeUnit.SECONDS))
          .hasCauseInstanceOf(CancellationException.class);
    }
  }

  @Test
  void containerRemovedWhenStdinWriteFails() {
    var failing =
        new PublishSandboxRunner(
            docker,
            sandboxProps(),
            publishProps(),
            bytes ->
                new InputStream() {
                  @Override
                  public int read() throws IOException {
                    throw new IOException("injected stdin failure");
                  }
                });

    assertThatThrownBy(() ->
            failing.run(request("echo never", Duration.ofSeconds(60)), new CancellationToken()))
        .isInstanceOf(SandboxInfraException.class)
        .hasMessageNotContaining(TOKEN);
  }

  @Test
  void outputIsCapped() {
    var result = exec("head -c 3145728 /dev/zero | tr '\\0' a");

    assertThat(result.output().length()).isLessThanOrEqualTo(MAX_OUTPUT + MARKER.length());
    assertThat(result.output()).endsWith(MARKER.strip());
  }

  @Test
  void secretNeverLogged() throws Exception {
    Logger root = (Logger) LoggerFactory.getLogger(Logger.ROOT_LOGGER_NAME);
    // The HTTP wire log dumps the hijacked stdin at DEBUG. This test pins it to INFO the way the
    // shipped config does, so it checks the token against every other logger at DEBUG. The pin
    // itself is checked by PublishSandboxConfigTest.wireLogPinnedInShippedConfig.
    Logger wire = (Logger) LoggerFactory.getLogger("org.apache.hc.client5.http.wire");
    Level previousRoot = root.getLevel();
    Level previousWire = wire.getLevel();
    var appender = new ListAppender<ILoggingEvent>();
    appender.start();
    root.addAppender(appender);
    root.setLevel(Level.DEBUG);
    wire.setLevel(Level.INFO);
    try {
      runner.run(
          request("cat /run/publish/.npmrc", Duration.ofSeconds(60)), new CancellationToken());
    } finally {
      root.detachAppender(appender);
      root.setLevel(previousRoot);
      wire.setLevel(previousWire);
    }

    assertThat(appender.list).isNotEmpty();
    for (ILoggingEvent event : appender.list) {
      String text = event.getFormattedMessage();
      if (event.getThrowableProxy() != null) {
        text += " " + event.getThrowableProxy().getMessage();
      }
      assertThat(text).doesNotContain(TOKEN).doesNotContain(base64(TOKEN));
    }
  }

  private static PublishSandboxResult exec(String command) {
    return runner.run(request(command, Duration.ofSeconds(60)), new CancellationToken());
  }

  private Future<PublishSandboxResult> submit(
      ExecutorService pool, String command, Duration timeout) {
    return pool.submit(() -> runner.run(request(command, timeout), new CancellationToken()));
  }

  /** A run whose credentials are the {@code .npmrc} holding {@link #TOKEN}. */
  private static PublishSandboxRequest request(String command, Duration timeout) {
    return new PublishSandboxRequest(
        IMAGE, inputTar(), credentials(TOKEN), List.of(TOKEN), command, timeout);
  }

  /** A package tar holding one file, as the publish flow sends it. */
  private static Path inputTar() {
    try {
      Path inputTar = Files.createTempFile(tmp, "in-", ".tar");
      try (var tar = new TarArchiveOutputStream(Files.newOutputStream(inputTar))) {
        addFile(tar, "package.json", "{}\n", 0644);
      }
      return inputTar;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static byte[] credentials(String token) {
    try {
      var bytes = new ByteArrayOutputStream();
      try (var tar = new TarArchiveOutputStream(bytes)) {
        addFile(tar, ".npmrc", "//registry.npmjs.org/:_authToken=" + token + "\n", 0644);
      }
      return bytes.toByteArray();
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void addFile(TarArchiveOutputStream tar, String name, String content, int mode)
      throws IOException {
    byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
    TarArchiveEntry entry = new TarArchiveEntry(name);
    entry.setSize(bytes.length);
    entry.setMode(mode);
    tar.putArchiveEntry(entry);
    tar.write(bytes);
    tar.closeArchiveEntry();
  }

  private static SandboxProperties sandboxProps() {
    return new SandboxProperties(
        DOCKER_HOST, RUNTIME, 4, Duration.ofSeconds(180), IMAGE, "/usr/local/bin/check.sh");
  }

  private static PublishSandboxProperties publishProps() {
    return new PublishSandboxProperties(
        true, "emitkit-publish", PROXY, IMAGE, Duration.ofMinutes(5), 2, MAX_OUTPUT);
  }

  private static void buildTestImage() throws IOException {
    var context = new ByteArrayOutputStream();
    try (var tar = new TarArchiveOutputStream(context)) {
      addFile(tar, "Dockerfile", "FROM alpine:3.20\nRUN apk add --no-cache curl\n", 0644);
    }
    docker
        .buildImageCmd()
        .withTags(Set.of(IMAGE))
        .withTarInputStream(new ByteArrayInputStream(context.toByteArray()))
        .exec(new BuildImageResultCallback())
        .awaitImageId();
  }

  /** A busybox httpd on the publish network, reachable from the sandbox as {@code verdaccio}. */
  private static void runMock() {
    String id =
        docker
            .createContainerCmd("busybox:1.37")
            .withName(MOCK_NAME)
            .withEntrypoint(
                "sh",
                "-c",
                "mkdir -p /www && echo ok > /www/index.html && exec httpd -f -p 8080 -h /www")
            .exec()
            .getId();
    docker
        .connectToNetworkCmd()
        .withContainerId(id)
        .withNetworkId("emitkit-publish")
        .withContainerNetwork(new ContainerNetwork().withAliases(List.of("verdaccio")))
        .exec();
    docker.startContainerCmd(id).exec();
  }

  /** Waits until the proxy answers a plain-HTTP request through the stack. */
  private static void awaitProxy() {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
    String probe = "curl -s -o /dev/null -w '%{http_code}' --max-time 5 http://verdaccio:8080/";
    while (!"200".equals(exec(probe).output())) {
      if (System.nanoTime() > deadline) {
        throw new AssertionError("publish egress proxy not ready within 60s");
      }
      sleep(500);
    }
  }

  private static void compose(String... args) {
    var command = new ArrayList<String>(List.of("docker", "compose", "-p", PROJECT));
    command.addAll(List.of("-f", EGRESS.resolve("docker-compose.yml").toString()));
    command.addAll(List.of("-f", EGRESS.resolve("docker-compose.e2e.yml").toString()));
    command.addAll(List.of(args));
    try {
      var builder = new ProcessBuilder(command).redirectErrorStream(true);
      builder.environment().put("DOCKER_HOST", DOCKER_HOST);
      Process process = builder.start();
      String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
      if (!process.waitFor(5, TimeUnit.MINUTES) || process.exitValue() != 0) {
        throw new IllegalStateException("docker compose " + args[0] + " failed: " + output);
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static boolean composeAvailable() {
    try {
      Process process =
          new ProcessBuilder("docker", "compose", "version").redirectErrorStream(true).start();
      process.getInputStream().readAllBytes();
      return process.waitFor(30, TimeUnit.SECONDS) && process.exitValue() == 0;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private static boolean daemonReachable() {
    try {
      docker.pingCmd().exec();
      return true;
    } catch (RuntimeException e) {
      return false;
    }
  }

  private static String awaitRunningContainerId() {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (true) {
      List<Container> running =
          sandboxContainers().stream().filter(c -> "running".equals(c.getState())).toList();
      if (!running.isEmpty()) {
        return running.get(0).getId();
      }
      if (System.nanoTime() > deadline) {
        throw new AssertionError("no running sandbox container within 30s");
      }
      sleep(100);
    }
  }

  /** Polls until the container has written {@code path}, which the run's command does. */
  private static void awaitContainerFile(String id, String path) {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
    while (true) {
      try (InputStream in = docker.copyArchiveFromContainerCmd(id, path).exec()) {
        in.readAllBytes();
        return;
      } catch (NotFoundException e) {
        if (System.nanoTime() > deadline) {
          throw new AssertionError("container did not write " + path + " within 30s");
        }
        sleep(100);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
    }
  }

  private static byte[] readIfPresent(Path file) throws IOException {
    try {
      return Files.readAllBytes(file);
    } catch (NoSuchFileException e) {
      return new byte[0];
    }
  }

  private static void noSandboxContainersLeft() {
    assertThat(sandboxContainers()).isEmpty();
  }

  private static List<Container> sandboxContainers() {
    return docker
        .listContainersCmd()
        .withShowAll(true)
        .withLabelFilter(Map.of(DockerSandboxRunner.LABEL_SANDBOX, "true"))
        .exec();
  }

  private static Set<Path> regularFiles(Path dir) throws IOException {
    try (Stream<Path> files = Files.list(dir)) {
      return files.filter(Files::isRegularFile).collect(Collectors.toSet());
    }
  }

  private static String base64(String text) {
    return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
  }

  /** ISO-8859-1 maps every byte to one char, so a byte-level search for ASCII text is exact. */
  private static String latin1(byte[] bytes) {
    return new String(bytes, StandardCharsets.ISO_8859_1);
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
