package dev.emitkit.worker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerCmd;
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
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;

/**
 * A publish egress stack for the publisher ITs: the Task 1 compose stack with its e2e overlay, a
 * pinned registry on {@code emitkit-publish} and a {@link PublishSandboxRunner} on the same daemon.
 * The npm stack runs Verdaccio, and the PyPI stack runs pypiserver with an htpasswd file that
 * checks the token. Neither registry has an uplink, so nothing reaches the public registries. Each
 * sandbox image is the publisher's own tools and nothing more. Start one stack per test class and
 * close it at the end: close removes everything this stack created.
 */
public final class PublishStack implements AutoCloseable {

  /** The npm registry as a sandbox sees it: plain HTTP through the proxy, on the e2e overlay. */
  public static final String REGISTRY_URL = "http://verdaccio:4873";

  /** The PyPI upload endpoint as a sandbox sees it: plain HTTP through the proxy. */
  public static final String PYPI_URL = "http://pypiserver:8080/";

  /** The Verdaccio release the npm tests run against. */
  static final String VERDACCIO_IMAGE = "verdaccio/verdaccio:6.11.5";

  /** The pypiserver release the PyPI tests run against. */
  static final String PYPISERVER_IMAGE = "pypiserver/pypiserver:v2.4.0";

  /** The Node base of deploy/docker/publisher/Dockerfile, by the same digest. */
  private static final String NODE_BASE =
      "node:20.20.2-bookworm-slim@sha256:2cf067cfed83d5ea958367df9f966191a942351a2df77d6f0193e162b5febfc0";

  /** The PATH of the publisher image, so the venv's tools come first. */
  private static final String PYTOOLS_PATH =
      "/opt/venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin";

  private static final String RUNTIME = System.getProperty("sandbox.runtime", "runc");
  private static final String DOCKER_HOST =
      System.getProperty("sandbox.docker-host", "unix:///var/run/docker.sock");
  private static final Path EGRESS =
      Path.of("../../deploy/sandbox/publish-egress").toAbsolutePath().normalize();
  private static final Path PUBLISHER =
      Path.of("../../deploy/docker/publisher").toAbsolutePath().normalize();
  private static final String PROXY = "http://emitkit-publish-proxy:3128";
  private static final String NETWORK = "emitkit-publish";
  private static final String PROJECT = "pubstack-it-" + System.nanoTime();
  private static final int MAX_OUTPUT = 1 << 20;
  private static final Duration READY_WITHIN = Duration.ofSeconds(90);
  private static final Duration BUILD_WITHIN = Duration.ofMinutes(15);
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

  /**
   * What differs between the npm and PyPI stacks, one value per registry. Everything else (compose,
   * network, runner, inspection, cleanup) is shared.
   *
   * @param name names the test images
   * @param registryImage the registry image, pinned by tag
   * @param alias the registry's name on the publish network
   * @param registryArgs the registry container's command; empty keeps the image's own
   * @param files the registry's config files for a token, keyed by their full path in the container
   * @param sandboxBase the image the sandbox layer sits on; null builds the publisher's pytools
   *     stage
   * @param sandboxEnv the ENV of the sandbox layer
   * @param readyFiles the credentials the readiness check runs with
   * @param readyCommand run in the sandbox; exits 0 once the registry answers through the proxy
   */
  private record Flavor(
      String name,
      String registryImage,
      String alias,
      List<String> registryArgs,
      Function<String, Map<String, byte[]>> files,
      String sandboxBase,
      String sandboxEnv,
      Map<String, byte[]> readyFiles,
      String readyCommand) {}

  private static final Flavor NPM =
      new Flavor(
          "npm",
          VERDACCIO_IMAGE,
          "verdaccio",
          List.of(),
          token -> Map.of("verdaccio/conf/config.yaml", CONFIG.getBytes(StandardCharsets.UTF_8)),
          NODE_BASE,
          "HOME=/work",
          Map.of(".npmrc", new byte[0]),
          "npm ping --registry " + REGISTRY_URL);

  private static final Flavor PYPI =
      new Flavor(
          "pypi",
          PYPISERVER_IMAGE,
          "pypiserver",
          List.of("run", "-p", "8080", "-P", "/auth/htpasswd", "-a", "update", "/data/packages"),
          token -> Map.of("auth/htpasswd", htpasswd(token)),
          null,
          "HOME=/work TMPDIR=/work PATH=" + PYTOOLS_PATH,
          Map.of(),
          "python -c \"import urllib.request;"
              + " urllib.request.urlopen('"
              + PYPI_URL
              + "simple/', timeout=10)\"");

  private final DockerClient docker;
  private final Flavor flavor;
  private final String image;
  private final List<String> builtImages = new ArrayList<>();
  private PublishSandboxRunner runner;
  private String registryId;

  private PublishStack(DockerClient docker, Flavor flavor) {
    this.docker = docker;
    this.flavor = flavor;
    this.image = "emitkit/publish-" + flavor.name() + "-it:" + Ids.newUlid().toLowerCase();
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
   * Starts the npm stack (Verdaccio) and returns once the registry answers through the proxy.
   * Failures close what was started before they propagate.
   */
  public static PublishStack start() {
    return open(NPM, null);
  }

  /**
   * Starts the PyPI stack (pypiserver) for {@code token}, which is the only token its upload check
   * accepts. Returns once the index answers through the proxy.
   */
  public static PublishStack startPypi(String token) {
    return open(PYPI, Objects.requireNonNull(token, "token"));
  }

  private static PublishStack open(Flavor flavor, String token) {
    PublishStack stack = new PublishStack(SandboxConfig.newDockerClient(DOCKER_HOST), flavor);
    try {
      stack.up(token);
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

  /** The sandbox image of this stack, running as uid 10001 with HOME=/work. */
  public String image() {
    return image;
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
      if (!image.equals(container.getImage())) {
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
   * container, which is the only place that can reach it without a published port. Only the npm
   * stack has Verdaccio.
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
            .execCreateCmd(registryId)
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
    if (registryId != null) {
      // Registries declare their storage as a volume, which a plain remove leaves behind.
      attempt(
          failures,
          () ->
              removeQuietly(() ->
                  docker
                      .removeContainerCmd(registryId)
                      .withForce(true)
                      .withRemoveVolumes(true)
                      .exec()));
    }
    // Last built first: the sandbox image sits on the base.
    for (int i = builtImages.size() - 1; i >= 0; i--) {
      String built = builtImages.get(i);
      attempt(
          failures, () -> removeQuietly(() -> docker.removeImageCmd(built).withForce(true).exec()));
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

  private void up(String token) {
    pull(flavor.registryImage());
    buildSandboxImage();
    compose("up", "-d");
    startRegistry(token);
    runner =
        new PublishSandboxRunner(
            docker,
            new SandboxProperties(
                DOCKER_HOST, RUNTIME, 4, Duration.ofSeconds(180), image, "/usr/local/bin/check.sh"),
            new PublishSandboxProperties(
                true, NETWORK, PROXY, image, Duration.ofMinutes(5), 2, MAX_OUTPUT));
    awaitReady();
  }

  /**
   * The sandbox image: the registry's publisher base, then a layer with the publisher's environment
   * and uid. The PyPI base is the publisher Dockerfile's pytools stage, built by the docker CLI as
   * {@code compose} does, so the tests run the real tools.
   */
  private void buildSandboxImage() {
    String base = flavor.sandboxBase();
    if (base == null) {
      base = "emitkit/publish-pytools-it:" + Ids.newUlid().toLowerCase();
      builtImages.add(base);
      run(
          BUILD_WITHIN,
          List.of("docker", "build", "--target", "pytools", "-t", base, PUBLISHER.toString()));
    }
    var context = new ByteArrayOutputStream();
    try (var tar = new TarArchiveOutputStream(context)) {
      addFile(
          tar,
          "Dockerfile",
          "FROM " + base + "\nENV " + flavor.sandboxEnv() + "\nUSER 10001\n",
          0644);
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    // Recorded before the build, so a build that fails part way still has its tag removed.
    builtImages.add(image);
    docker
        .buildImageCmd()
        .withTags(Set.of(image))
        .withTarInputStream(new ByteArrayInputStream(context.toByteArray()))
        .exec(new BuildImageResultCallback())
        .awaitImageId();
  }

  /** The registry on the publish network at its alias, with its config files copied in. */
  private void startRegistry(String token) {
    CreateContainerCmd create =
        docker.createContainerCmd(flavor.registryImage()).withName(PROJECT + "-" + flavor.alias());
    if (!flavor.registryArgs().isEmpty()) {
      create.withCmd(flavor.registryArgs());
    }
    registryId = create.exec().getId();
    docker
        .copyArchiveToContainerCmd(registryId)
        .withRemotePath("/")
        .withTarInputStream(new ByteArrayInputStream(registryArchive(flavor.files().apply(token))))
        .exec();
    docker
        .connectToNetworkCmd()
        .withContainerId(registryId)
        .withNetworkId(NETWORK)
        .withContainerNetwork(new ContainerNetwork().withAliases(List.of(flavor.alias())))
        .exec();
    docker.startContainerCmd(registryId).exec();
  }

  /**
   * Polls the readiness command through the proxy until the registry answers, with a deadline. The
   * check runs the way a publish does: in a sandbox, through the proxy.
   */
  private void awaitReady() {
    long deadline = System.nanoTime() + READY_WITHIN.toNanos();
    while (true) {
      if (readyOnce()) {
        return;
      }
      if (System.nanoTime() > deadline) {
        throw new IllegalStateException("publish registry not ready within " + READY_WITHIN);
      }
      sleep(500);
    }
  }

  private boolean readyOnce() {
    Path input = null;
    try {
      input = Files.createTempFile("pubstack-ping-", ".tar");
      tarFile(input, "package.json", "{}\n");
      PublishSandboxResult result =
          runner.run(
              new PublishSandboxRequest(
                  image,
                  input,
                  tarOf(flavor.readyFiles()),
                  List.of(),
                  flavor.readyCommand(),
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

  /** The registry's config files, world readable: the registry reads them as its own user. */
  private static byte[] registryArchive(Map<String, byte[]> files) {
    var bytes = new ByteArrayOutputStream();
    try (var tar = new TarArchiveOutputStream(bytes)) {
      for (Map.Entry<String, byte[]> file : files.entrySet()) {
        addFile(tar, file.getKey(), file.getValue(), 0644);
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
    return bytes.toByteArray();
  }

  /**
   * One htpasswd line for the publish token: {@code {SHA}} followed by the Base64 of its SHA-1. The
   * file holds no token, only its digest.
   */
  private static byte[] htpasswd(String token) {
    byte[] digest;
    try {
      digest = MessageDigest.getInstance("SHA-1").digest(token.getBytes(StandardCharsets.UTF_8));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
    return ("__token__:{SHA}" + Base64.getEncoder().encodeToString(digest) + "\n")
        .getBytes(StandardCharsets.UTF_8);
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
    run(Duration.ofMinutes(5), command);
  }

  /**
   * Runs a docker CLI command against the sandbox daemon. A non-zero exit fails with its output. A
   * run past {@code within} is killed and fails too. The output goes to a file, so the wait is not
   * blocked by a full pipe, and the limit applies to the whole run.
   */
  private static void run(Duration within, List<String> command) {
    Path output = null;
    String name = command.get(0) + " " + command.get(1);
    try {
      output = Files.createTempFile("pubstack-cli-", ".log");
      var builder =
          new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(output.toFile());
      builder.environment().put("DOCKER_HOST", DOCKER_HOST);
      Process process = builder.start();
      if (!process.waitFor(within.toMillis(), TimeUnit.MILLISECONDS)) {
        process.destroyForcibly();
        throw new IllegalStateException(name + " timed out after " + within);
      }
      if (process.exitValue() != 0) {
        throw new IllegalStateException(name + " failed: " + Files.readString(output));
      }
    } catch (IOException e) {
      throw new IllegalStateException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } finally {
      if (output != null) {
        deleteQuietly(output);
      }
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

  private void pull(String reference) {
    int colon = reference.lastIndexOf(':');
    try {
      docker
          .pullImageCmd(reference.substring(0, colon))
          .withTag(reference.substring(colon + 1))
          .start()
          .awaitCompletion();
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
    addFile(tar, name, content.getBytes(StandardCharsets.UTF_8), mode);
  }

  private static void addFile(TarArchiveOutputStream tar, String name, byte[] bytes, int mode)
      throws IOException {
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
