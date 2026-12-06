package dev.emitkit.worker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.async.ResultCallback;
import com.github.dockerjava.api.exception.DockerClientException;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.model.Frame;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs a registry publish command in a container on the sandbox daemon. The container joins the
 * internal publish network, whose only exit is the egress proxy. Credentials arrive on stdin into a
 * tmpfs at {@code /run/publish}, so they never reach the command line, the environment, a volume or
 * the host disk. Output is read through an attach, with the daemon's log driver off, so it never
 * reaches the daemon's disk either. The container is removed on every path.
 */
public class PublishSandboxRunner {

  /** Appended when the output is cut. */
  static final String TRUNCATED = "\n[output truncated]";

  private static final int DEFAULT_PROXY_PORT = 3128;
  private static final Duration STDIN_WAIT = Duration.ofSeconds(30);
  private static final Duration LOG_WAIT = Duration.ofMinutes(1);
  private static final long POLL_MS = 500;
  private static final Logger log = LoggerFactory.getLogger(PublishSandboxRunner.class);

  private final DockerClient docker;
  private final SandboxProperties sandbox;
  private final PublishSandboxProperties properties;
  private final Function<byte[], InputStream> stdinSource;
  private final Semaphore permits;

  PublishSandboxRunner(
      DockerClient docker, SandboxProperties sandbox, PublishSandboxProperties properties) {
    this(docker, sandbox, properties, ByteArrayInputStream::new);
  }

  /**
   * {@code stdinSource} turns the credentials into the stream fed to the container. Production
   * passes the bytes through; a test passes a stream that fails.
   */
  PublishSandboxRunner(
      DockerClient docker,
      SandboxProperties sandbox,
      PublishSandboxProperties properties,
      Function<byte[], InputStream> stdinSource) {
    this.docker = Objects.requireNonNull(docker, "docker");
    this.sandbox = Objects.requireNonNull(sandbox, "sandbox");
    this.properties = Objects.requireNonNull(properties, "properties");
    this.stdinSource = Objects.requireNonNull(stdinSource, "stdinSource");
    if (properties.network() == null || properties.network().isBlank()) {
      throw new IllegalArgumentException(
          "emitkit.publish.sandbox.network must be set when the publish sandbox is enabled");
    }
    if (properties.timeout().compareTo(SandboxSweeper.MAX_RUN) >= 0) {
      throw new IllegalArgumentException(
          "emitkit.publish.sandbox.timeout must be under "
              + SandboxSweeper.MAX_RUN
              + ", got "
              + properties.timeout());
    }
    if (properties.maxConcurrent() < 1) {
      throw new IllegalArgumentException(
          "emitkit.publish.sandbox.max-concurrent must be at least 1");
    }
    proxy(properties.proxyUrl());
    this.permits = new Semaphore(properties.maxConcurrent(), true);
  }

  /** Runs the command once. Throws {@link SandboxInfraException} for a Docker or stdin failure. */
  public PublishSandboxResult run(PublishSandboxRequest req, CancellationToken token) {
    Objects.requireNonNull(req, "req");
    Objects.requireNonNull(req.inputTar(), "req.inputTar");
    Objects.requireNonNull(req.credentialsTar(), "req.credentialsTar");
    Objects.requireNonNull(req.command(), "req.command");
    Objects.requireNonNull(token, "token");
    Duration timeout = req.timeout() != null ? req.timeout() : properties.timeout();
    if (timeout.compareTo(SandboxSweeper.MAX_RUN) >= 0) {
      throw new IllegalArgumentException(
          "publish sandbox timeout must be under " + SandboxSweeper.MAX_RUN + ", got " + timeout);
    }
    List<String> secrets = req.secretValues() == null ? List.of() : req.secretValues();
    DockerSandboxRunner.acquirePermit(permits, token);
    try {
      return execute(req, timeout, secrets, token);
    } finally {
      permits.release();
    }
  }

  private PublishSandboxResult execute(
      PublishSandboxRequest req, Duration timeout, List<String> secrets, CancellationToken token) {
    DockerSandboxRunner.throwIfCancelled(token);
    String image = req.image() != null ? req.image() : properties.image();
    ResultCallback.Adapter<Frame> attach = new ResultCallback.Adapter<>();
    Capture logs = new Capture(properties.maxOutputBytes() + overlap(secrets));
    String containerId = null;
    Path archive = null;
    try {
      archive = Files.createTempFile("publish-in-", ".tar");
      DockerSandboxRunner.writeInputArchive(req.inputTar(), archive);
      containerId =
          DockerSandboxRunner.createContainer(
              docker, sandbox.runtime(), image, profile(req.command()));
      try (InputStream in = Files.newInputStream(archive)) {
        docker
            .copyArchiveToContainerCmd(containerId)
            .withRemotePath("/io")
            .withTarInputStream(in)
            .exec();
      }
      Stdin stdin = new Stdin(stdinSource.apply(req.credentialsTar()));
      attachStdin(containerId, stdin, attach);
      attachOutput(containerId, logs);
      docker.startContainerCmd(containerId).exec();
      feedCredentials(containerId, stdin, attach);

      boolean timedOut = DockerSandboxRunner.awaitExit(docker, containerId, timeout, token);
      String output = readOutput(logs, secrets);
      if (timedOut) {
        log.warn("publish sandbox container {} timed out", containerId);
        return new PublishSandboxResult(-1, output, true);
      }
      int exitCode = exitCode(containerId);
      log.info("publish sandbox container {} exited with code {}", containerId, exitCode);
      return new PublishSandboxResult(exitCode, output, false);
    } catch (CancellationException | SandboxInfraException e) {
      throw e;
    } catch (IOException | DockerException | DockerClientException e) {
      throw DockerSandboxRunner.infra(e);
    } catch (RuntimeException e) {
      // The Docker transport wraps socket failures in a plain RuntimeException.
      if (e.getCause() instanceof IOException) {
        throw DockerSandboxRunner.infra(e);
      }
      throw e;
    } finally {
      // Cleanup runs with the interrupt flag cleared, so Docker calls are not aborted.
      boolean interrupted = Thread.interrupted();
      try {
        closeQuietly(attach);
        closeQuietly(logs);
        if (containerId != null) {
          DockerSandboxRunner.remove(docker, containerId);
        }
        DockerSandboxRunner.deleteQuietly(archive);
      } finally {
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  /**
   * Attaches stdin before the start, so the credentials can be fed the moment the container runs.
   * Docker-java writes stdin on its own thread and does not report a failure, so the stream records
   * its outcome.
   */
  private void attachStdin(
      String containerId, InputStream stdin, ResultCallback.Adapter<Frame> attach) {
    docker
        .attachContainerCmd(containerId)
        .withStdIn(stdin)
        .withStdOut(false)
        .withStdErr(false)
        .withFollowStream(true)
        .exec(attach);
    try {
      if (!attach.awaitStarted(STDIN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new SandboxInfraException("sandbox stdin did not attach in time", null);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CancellationException("interrupted while attaching the sandbox stdin");
    }
  }

  /**
   * Attaches stdout and stderr before the start, so no output is lost. This attach is the only
   * reader of the output, since the daemon keeps no log of the container. It is separate from the
   * stdin attach, so closing stdin does not end the capture.
   */
  private void attachOutput(String containerId, Capture logs) {
    docker
        .attachContainerCmd(containerId)
        .withStdOut(true)
        .withStdErr(true)
        .withFollowStream(true)
        .exec(logs);
    try {
      if (!logs.awaitStarted(STDIN_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new SandboxInfraException("sandbox output did not attach in time", null);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CancellationException("interrupted while attaching the sandbox output");
    }
  }

  /**
   * Waits until the credentials are fully written, then closes the attach stream. Closing it ends
   * stdin, so {@code tar} sees EOF; docker-java never half-closes the socket by itself. A failed
   * source is fatal. A container that exits first has nothing left to read.
   */
  private void feedCredentials(
      String containerId, Stdin stdin, ResultCallback.Adapter<Frame> attach) throws IOException {
    long deadline = System.nanoTime() + STDIN_WAIT.toNanos();
    while (!stdin.await(POLL_MS)) {
      if (!running(containerId)) {
        return;
      }
      if (System.nanoTime() > deadline) {
        throw new SandboxInfraException("sandbox credentials were not read in time", null);
      }
    }
    if (stdin.failure() != null) {
      throw new SandboxInfraException("could not write the sandbox credentials", stdin.failure());
    }
    attach.close();
  }

  private boolean running(String containerId) {
    return Boolean.TRUE.equals(
        docker.inspectContainerCmd(containerId).exec().getState().getRunning());
  }

  private int exitCode(String containerId) {
    Long code = docker.inspectContainerCmd(containerId).exec().getState().getExitCodeLong();
    return code == null ? -1 : code.intValue();
  }

  /**
   * Waits for the output attach to end (the container has stopped), masks the secrets and caps the
   * size. The capture keeps {@code cap + overlap} bytes (see {@link #overlap}). When the output is
   * cut, the last {@code overlap} characters are dropped too, because a straddling secret can leave
   * a visible prefix shorter than its own length. The cap counts characters of the decoded text,
   * which is bytes for ASCII output.
   */
  private String readOutput(Capture logs, List<String> secrets) {
    int cap = properties.maxOutputBytes();
    int overlap = overlap(secrets);
    try {
      if (!logs.awaitCompletion(LOG_WAIT.toMillis(), TimeUnit.MILLISECONDS)) {
        throw new SandboxInfraException("sandbox output did not finish in time", null);
      }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CancellationException("interrupted while reading the sandbox output");
    }
    String redacted = SecretRedactor.redact(logs.text(), secrets);
    if (!logs.exceeded() && redacted.length() <= cap) {
      return redacted;
    }
    int keep = Math.max(0, Math.min(redacted.length(), cap) - overlap);
    return redacted.substring(0, keep) + TRUNCATED;
  }

  /**
   * Bytes kept beyond the cap. At least twice the longest secret, so a secret the cap would split
   * is whole in the capture and gets masked.
   */
  private static int overlap(List<String> secrets) {
    int longest =
        secrets.stream()
            .filter(Objects::nonNull)
            .mapToInt(s -> s.getBytes(StandardCharsets.UTF_8).length)
            .max()
            .orElse(0);
    return 2 * longest + 8;
  }

  /** The publish container: the proxy network, the tmpfs for /work and the credentials, stdin. */
  ContainerProfile profile(String command) {
    String proxyUrl = properties.proxyUrl();
    URI proxy = proxy(proxyUrl);
    int port = proxy.getPort() == -1 ? DEFAULT_PROXY_PORT : proxy.getPort();
    String host = proxy.getHost();
    String javaProxy =
        "-Dhttps.proxyHost="
            + host
            + " -Dhttps.proxyPort="
            + port
            + " -Dhttp.proxyHost="
            + host
            + " -Dhttp.proxyPort="
            + port;
    return new ContainerProfile(
        properties.network(),
        Map.of(
            // exec: Docker makes a tmpfs noexec unless asked, and the build runs its tools from
            // /work.
            "/work", "rw,exec,size=512m,uid=10001",
            "/run/publish", "rw,noexec,nosuid,nodev,size=1m,uid=10001,gid=10001,mode=0700"),
        List.of(
            "HTTPS_PROXY=" + proxyUrl,
            "HTTP_PROXY=" + proxyUrl,
            "https_proxy=" + proxyUrl,
            "http_proxy=" + proxyUrl,
            "JAVA_TOOL_OPTIONS=" + javaProxy),
        true,
        // No daemon log: the output is read through the attach only.
        true,
        "cp /io/in.tar /work/in.tar && tar -xf - -C /run/publish && chmod -R go-rwx /run/publish"
            + " && cd /work && tar -xf /work/in.tar && "
            + command
            + "; rc=$?; exit $rc");
  }

  private static URI proxy(String url) {
    URI uri;
    try {
      uri = URI.create(url);
    } catch (IllegalArgumentException e) {
      throw new IllegalArgumentException("emitkit.publish.sandbox.proxy-url is not a valid URL", e);
    }
    if (uri.getHost() == null) {
      throw new IllegalArgumentException("emitkit.publish.sandbox.proxy-url must name a host");
    }
    return uri;
  }

  private static void closeQuietly(ResultCallback.Adapter<Frame> attach) {
    try {
      attach.close();
    } catch (IOException | RuntimeException e) {
      // Closing the stream is best effort; removing the container ends it anyway.
      log.debug("could not close the publish sandbox stdin stream");
    }
  }

  /** Feeds the credentials to the attach stream and records when the feed ends or fails. */
  private static final class Stdin extends FilterInputStream {

    private final CountDownLatch done = new CountDownLatch(1);
    private volatile IOException failure;

    Stdin(InputStream in) {
      super(in);
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
      try {
        int n = in.read(b, off, len);
        if (n < 0) {
          done.countDown();
        }
        return n;
      } catch (IOException e) {
        failure = e;
        done.countDown();
        throw e;
      }
    }

    @Override
    public int read() throws IOException {
      byte[] one = new byte[1];
      int n = read(one, 0, 1);
      return n < 0 ? -1 : one[0] & 0xff;
    }

    /** True once the feed reached EOF or failed, within {@code millis}. */
    boolean await(long millis) {
      try {
        return done.await(millis, TimeUnit.MILLISECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new CancellationException("interrupted while feeding the sandbox stdin");
      }
    }

    IOException failure() {
      return failure;
    }
  }

  /** Keeps the first {@code limit} bytes of the logs and notes when more followed. */
  private static final class Capture extends ResultCallback.Adapter<Frame> {

    private final int limit;
    private final ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    private boolean exceeded;

    Capture(int limit) {
      this.limit = limit;
    }

    @Override
    public void onNext(Frame frame) {
      byte[] payload = frame.getPayload();
      if (payload == null) {
        return;
      }
      int room = limit - bytes.size();
      if (payload.length > room) {
        bytes.write(payload, 0, room);
        exceeded = true;
      } else {
        bytes.write(payload, 0, payload.length);
      }
    }

    boolean exceeded() {
      return exceeded;
    }

    String text() {
      return bytes.toString(StandardCharsets.UTF_8);
    }
  }
}
