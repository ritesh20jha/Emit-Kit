package dev.emitkit.worker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.InspectContainerResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.ContainerNetwork;
import com.github.dockerjava.core.command.BuildImageResultCallback;
import com.github.dockerjava.core.command.ExecStartResultCallback;
import dev.emitkit.common.id.Ids;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

/**
 * A publish egress stack for the publisher ITs: the Task 1 compose stack with its e2e overlay, a
 * pinned Verdaccio registry on {@code emitkit-publish} at the alias {@code verdaccio}, and a {@link
 * PublishSandboxRunner} on the same daemon. Verdaccio has no uplink, so nothing reaches npmjs. The
 * sandbox image is the pinned publisher Node base with npm, and nothing else. Start one stack per
 * test class and close it at the end: close removes everything this stack created.
 */
public final class PublishStack implements AutoCloseable {

  /** The registry as a sandbox sees it: plain HTTP through the proxy, on the e2e overlay. */
  public static final String REGISTRY_URL = "http://verdaccio:4873";

  /** The Verdaccio release the tests run against. */
  static final String VERDACCIO_IMAGE = "verdaccio/verdaccio:6.11.5";

  /** The Node base of deploy/docker/publisher/Dockerfile, by the same digest. */
  private static final String NODE_BASE =
      "node:20.20.2-bookworm-slim@sha256:2cf067cfed83d5ea958367df9f966191a942351a2df77d6f0193e162b5febfc0";

  private static final String RUNTIME = System.getProperty("sandbox.runtime", "runc");
  private static final String DOCKER_HOST =
      System.getProperty("sandbox.docker-host", "unix:///var/run/docker.sock");
  private static final Path EGRESS =
      Path.of("../../deploy/sandbox/publish-egress").toAbsolutePath().normalize();
  private static final String PROXY = "http://emitkit-publish-proxy:3128";
  private static final String NETWORK = "emitkit-publish";
  private static final String PROJECT = "pubstack-it-" + System.nanoTime();
  private static final String VERDACCIO_NAME = PROJECT + "-verdaccio";
  private static final String IMAGE = "emitkit/publish-npm-it:" + Ids.newUlid().toLowerCase();
  private static final int MAX_OUTPUT = 1 << 20;
  private static final Duration READY_WITHIN = Duration.ofSeconds(90);
  private static final String CONFIG =
      """
      storage: /verdaccio/storage/data
      auth:
        htpasswd:
          file: /verdaccio/storage/htpasswd
      packages:
        '**':
          access: $all
          publish: $authenticated
          unpublish: $authenticated
      log:
        type: stdout
        format: pretty
        level: warn
      listen: 0.0.0.0:4873
      """;

  private final DockerClient docker;
  private PublishSandboxRunner runner;
  private String verdaccioId;
  private boolean imageBuilt;

  private PublishStack(DockerClient docker) {
    this.docker = docker;
  }

  /** True when a Docker daemon answers at the sandbox host and {@code docker compose} runs. */
  public static boolean available() {
    if (!composeAvailable()) {
      return false;
    }
    try (DockerClient docker = SandboxConfig.newDockerClient(DOCKER_HOST)) {
      docker.pingCmd().exec();
      return true;
    } catch (RuntimeException | IOException e) {
      return false;
    }
  }

  /**
   * Starts the stack and returns once the registry answers through the proxy. Failures close what
   * was started before they propagate.
   */
  public static PublishStack start() {
    PublishStack stack = new PublishStack(SandboxConfig.newDockerClient(DOCKER_HOST));
    try {
      stack.up();
      return stack;
    } catch (Throwable failure) {
      try {
        stack.close();
      } catch (RuntimeException | Error cleanup) {
        failure.addSuppressed(cleanup);
      }
      throw failure;
    }
  }

  /** The runner on this stack's daemon, with the publish network, proxy and {@link #image()}. */
  public PublishSandboxRunner runner() {
    return runner;
  }

  /** The sandbox image: the pinned Node base with npm, running as uid 10001 with HOME=/work. */
  public String image() {
    return IMAGE;
  }

  /**
   * The configuration of each running sandbox container of this stack's image, as the daemon holds
   * it: env, command, entrypoint, binds, mounts and labels. Empty when none is running.
   */
  public List<String> runningSandboxConfigs() {
    List<String> configs = new ArrayList<>();
    for (Container container :
        docker
            .listContainersCmd()
            .withLabelFilter(Map.of(DockerSandboxRunner.LABEL_SANDBOX, "true"))
            .exec()) {
      if (!IMAGE.equals(container.getImage())) {
        continue;
      }
      try {
        InspectContainerResponse inspect = docker.inspectContainerCmd(container.getId()).exec();
        if (!Boolean.TRUE.equals(inspect.getState().getRunning())) {
          continue;
        }
        var config = inspect.getConfig();
        configs.add(
            Arrays.toString(config.getEnv())
                + Arrays.toString(config.getCmd())
                + Arrays.toString(config.getEntrypoint())
                + Arrays.toString(inspect.getHostConfig().getBinds())
                + inspect.getMounts()
                + config.getLabels());
      } catch (NotFoundException e) {
        // The container exited and was removed after the listing.
      }
    }
    return configs;
  }

  /**
   * Creates a Verdaccio user and returns its token. The user is created inside the registry
   * container, which is the only place that can reach it without a published port.
   *
   * @return the token; the caller decides where it goes
   * @throws IllegalStateException if Verdaccio refuses the user
   */
  public String createUser(String name, String password) {
    String script =
        "fetch('http://127.0.0.1:4873/-/user/org.couchdb.user:' + process.argv[1], {"
            + "method: 'PUT', headers: {'content-type': 'application/json'},"
            + " body: JSON.stringify({name: process.argv[1], password: process.argv[2]})"
            + "}).then(r => r.json()).then(j => {"
            + " if (!j.token) process.exit(1); process.stdout.write(j.token); })"
            + ".catch(() => process.exit(1));";
    ExecCreateCmdResponse exec =
        docker
            .execCreateCmd(verdaccioId)
            .withAttachStdout(true)
            .withAttachStderr(true)
            .withCmd("node", "-e", script, name, password)
            .exec();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    try {
      // Stderr is dropped: the token is the only output the caller needs.
      docker
          .execStartCmd(exec.getId())
          .exec(new ExecStartResultCallback(out, new ByteArrayOutputStream()))
          .awaitCompletion();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
    Long code = docker.inspectExecCmd(exec.getId()).exec().getExitCodeLong();
    if (code == null || code != 0) {
      throw new IllegalStateException("could not create the registry user");
    }
    return out.toString(StandardCharsets.UTF_8).strip();
  }

  @Override
  public void close() {
    // Each step runs even when an earlier one fails. The first failure is thrown, the rest are
    // attached to it.
    List<RuntimeException> failures = new ArrayList<>();
    if (verdaccioId != null) {
      // Verdaccio declares its storage as a volume, which a plain remove leaves behind.
      attempt(
          failures,
          () ->
              removeQuietly(() ->
                  docker
                      .removeContainerCmd(verdaccioId)
                      .withForce(true)
                      .withRemoveVolumes(true)
                      .exec()));
    }
    if (imageBuilt) {
      attempt(
          failures, () -> removeQuietly(() -> docker.removeImageCmd(IMAGE).withForce(true).exec()));
    }
    attempt(failures, () -> compose("down", "-v", "--remove-orphans"));
    attempt(failures, () -> closeQuietly(docker));
    if (!failures.isEmpty()) {
      RuntimeException first = failures.get(0);
      failures.stream().skip(1).forEach(first::addSuppressed);
      throw first;
    }
  }

  private static void attempt(List<RuntimeException> failures, Runnable step) {
    try {
      step.run();
    } catch (RuntimeException e) {
      failures.add(e);
    }
  }

  private void up() {
    pull("alpine", "3.20");
    pull("verdaccio/verdaccio", "6.11.5");
    buildTestImage();
    compose("up", "-d");
    startRegistry();
    runner =
        new PublishSandboxRunner(
            docker,
            new SandboxProperties(
                DOCKER_HOST, RUNTIME, 4, Duration.ofSeconds(180), IMAGE, "/usr/local/bin/check.sh"),
            new PublishSandboxProperties(
                true, NETWORK, PROXY, IMAGE, Duration.ofMinutes(5), 2, MAX_OUTPUT));
    awaitReady();
  }

  /** The Node base with npm, as the publisher image has it, and nothing more. */
  private void buildTestImage() {
    var context = new ByteArrayOutputStream();
    try (var tar = new TarArchiveOutputStream(context)) {
      addFile(tar, "Dockerfile", "FROM " + NODE_BASE + "\nENV HOME=/work\nUSER 10001\n", 0644);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    docker
        .buildImageCmd()
        .withTags(Set.of(IMAGE))
        .withTarInputStream(new ByteArrayInputStream(context.toByteArray()))
        .exec(new BuildImageResultCallback())
        .awaitImageId();
    imageBuilt = true;
  }

  /** Verdaccio on the publish network at the alias {@code verdaccio}, with the test config. */
  private void startRegistry() {
    verdaccioId =
        docker.createContainerCmd(VERDACCIO_IMAGE).withName(VERDACCIO_NAME).exec().getId();
    var config = new ByteArrayOutputStream();
    try (var archive = new TarArchiveOutputStream(config)) {
      addFile(archive, "config.yaml", CONFIG, 0644);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    docker
        .copyArchiveToContainerCmd(verdaccioId)
        .withRemotePath("/verdaccio/conf")
        .withTarInputStream(new ByteArrayInputStream(config.toByteArray()))
        .exec();
    docker
        .connectToNetworkCmd()
        .withContainerId(verdaccioId)
        .withNetworkId(NETWORK)
        .withContainerNetwork(new ContainerNetwork().withAliases(List.of("verdaccio")))
        .exec();
    docker.startContainerCmd(verdaccioId).exec();
  }

  /**
   * Polls {@code npm ping} through the proxy until the registry answers, with a deadline. The ping
   * is the publisher's own path: npm reaches the registry through the proxy, as a publish does.
   */
  private void awaitReady() {
    long deadline = System.nanoTime() + READY_WITHIN.toNanos();
    while (true) {
      if (pingOnce()) {
        return;
      }
      if (System.nanoTime() > deadline) {
        throw new IllegalStateException("publish registry not ready within " + READY_WITHIN);
      }
      sleep(500);
    }
  }

  private boolean pingOnce() {
    Path input = null;
    try {
      input = Files.createTempFile("pubstack-ping-", ".tar");
      tarFile(input, "package.json", "{}\n");
      PublishSandboxResult result =
          runner.run(
              new PublishSandboxRequest(
                  IMAGE,
                  input,
                  tarOf(Map.of(".npmrc", new byte[0])),
                  List.of(),
                  "npm ping --registry " + REGISTRY_URL,
                  Duration.ofSeconds(60)),
              new CancellationToken());
      return result.exitCode() == 0;
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } finally {
      deleteQuietly(input);
    }
  }

  /**
   * A credentials archive holding the given files, as the publish flow sends it. Entries are mode
   * 0600, as the registry config is.
   */
  public static byte[] tarOf(Map<String, byte[]> files) {
    var bytes = new ByteArrayOutputStream();
    try (var tar = new TarArchiveOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        TarArchiveEntry entry = new TarArchiveEntry(file.getKey());
        entry.setSize(file.getValue().length);
        entry.setMode(0600);
        tar.putArchiveEntry(entry);
        tar.write(file.getValue());
        tar.closeArchiveEntry();
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return bytes.toByteArray();
  }

  /** Writes a package archive at {@code file} holding one file, as the publish flow sends it. */
  public static void tarFile(Path file, String name, String content) {
    try (var tar = new TarArchiveOutputStream(Files.newOutputStream(file))) {
      addFile(tar, name, content, 0644);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  private static void deleteQuietly(Path file) {
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      // A leftover temp file holds nothing secret.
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

  private void pull(String repository, String tag) {
    try {
      docker.pullImageCmd(repository).withTag(tag).start().awaitCompletion();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }

  private static void closeQuietly(DockerClient docker) {
    try {
      docker.close();
    } catch (IOException e) {
      // The client holds no state that a later run needs.
    }
  }

  private static void removeQuietly(Runnable remove) {
    try {
      remove.run();
    } catch (NotFoundException e) {
      // Already gone.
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

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    }
  }
}
