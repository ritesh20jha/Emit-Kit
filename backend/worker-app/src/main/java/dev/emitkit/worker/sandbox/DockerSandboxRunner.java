package dev.emitkit.worker.sandbox;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerCmd;
import com.github.dockerjava.api.exception.DockerClientException;
import com.github.dockerjava.api.exception.DockerException;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.LogConfig;
import com.github.dockerjava.api.model.Volume;
import dev.emitkit.common.id.Ids;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Runs each check in its own container on the sandbox Docker daemon (spec 5.6). I/O goes through an
 * anonymous volume at {@code /io}, because {@code docker cp} cannot write into a tmpfs or read-only
 * rootfs.
 *
 * <p><b>Known risk:</b> {@code /io/out} is a writable anonymous volume on the daemon's disk, not a
 * tmpfs, so the {@code /work} limits do not bound it. Untrusted output is streamed past the caps
 * too, so copy-out bytes are bounded only by that disk. The run timeout limits the exposure, and
 * deployment (OPS-01) puts the daemon's data-root on a size-bounded filesystem. {@code /dev/shm} is
 * memory-backed and dies with the container. {@code /tmp} is read-only under runc (the read-only
 * rootfs) and memory-backed under runsc. So "cannot write outside /work" means no persistent
 * writes.
 */
public class DockerSandboxRunner implements SandboxRunner, SandboxSlots {

  private static final String IO = "/io";
  private static final String OUT_TAR = "out/out.tar";
  private static final String REPORT = "out/report.json";

  /** Label on every sandbox container; the sweeper removes stale ones by it. */
  static final String LABEL_SANDBOX = "emitkit.sandbox";

  private static final Duration POLL = Duration.ofMillis(500);
  private static final Logger log = LoggerFactory.getLogger(DockerSandboxRunner.class);

  private final DockerClient docker;
  private final SandboxProperties properties;
  private final ContainerProfile profile;
  private final Semaphore permits;

  /** Creates a runner for check containers. {@code maxConcurrent} must be at least 1. */
  public DockerSandboxRunner(DockerClient docker, SandboxProperties properties) {
    this(
        docker,
        properties,
        ContainerProfile.check(Objects.requireNonNull(properties, "properties")));
  }

  DockerSandboxRunner(DockerClient docker, SandboxProperties properties, ContainerProfile profile) {
    this.docker = Objects.requireNonNull(docker, "docker");
    this.properties = Objects.requireNonNull(properties, "properties");
    this.profile = Objects.requireNonNull(profile, "profile");
    if (properties.maxConcurrent() < 1) {
      throw new IllegalArgumentException("emitkit.sandbox.max-concurrent must be at least 1");
    }
    this.permits = new Semaphore(properties.maxConcurrent(), true);
  }

  @Override
  public SandboxResult run(SandboxRequest req, CancellationToken token) {
    Objects.requireNonNull(req, "req");
    Objects.requireNonNull(req.inputTar(), "req.inputTar");
    Objects.requireNonNull(token, "token");
    if (req.timeout() != null && req.timeout().compareTo(SandboxSweeper.MAX_RUN) >= 0) {
      throw new IllegalArgumentException(
          "sandbox timeout must be under " + SandboxSweeper.MAX_RUN + ", got " + req.timeout());
    }
    acquirePermit(permits, token);
    try {
      return execute(req, token);
    } finally {
      permits.release();
    }
  }

  @Override
  public SandboxSlotSnapshot snapshot() {
    int total = properties.maxConcurrent();
    return new SandboxSlotSnapshot(
        total - permits.availablePermits(), total, permits.getQueueLength());
  }

  /** Waits for a permit, failing fast if the run is cancelled while it waits. */
  static void acquirePermit(Semaphore permits, CancellationToken token) {
    try {
      do {
        throwIfCancelled(token);
      } while (!permits.tryAcquire(POLL.toMillis(), TimeUnit.MILLISECONDS));
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new CancellationException("interrupted while waiting for a sandbox permit");
    }
  }

  private SandboxResult execute(SandboxRequest req, CancellationToken token) {
    throwIfCancelled(token);
    String image = req.image() != null ? req.image() : properties.image();
    Duration timeout = req.timeout() != null ? req.timeout() : properties.timeout();
    String containerId = null;
    Path archive = null;
    try {
      archive = Files.createTempFile("sandbox-in-", ".tar");
      writeInputArchive(req.inputTar(), archive);
      containerId = create(image, profile);
      try (InputStream in = Files.newInputStream(archive)) {
        var copy = docker.copyArchiveToContainerCmd(containerId);
        copy.withRemotePath(IO).withTarInputStream(in).exec();
      }
      docker.startContainerCmd(containerId).exec();
      if (awaitExit(docker, containerId, timeout, token)) {
        return new SandboxResult(null, null, true);
      }
      throwIfCancelled(token);
      var copyOut = docker.copyArchiveFromContainerCmd(containerId, IO + "/out");
      Extracted outputs = null;
      try (InputStream out = copyOut.exec()) {
        outputs = extractOutputs(out, new OutputLimits(4 << 20, 600L << 20, 16));
      } catch (IOException | RuntimeException e) {
        // Closing can fail after extraction; do not leak the temp file.
        deleteQuietly(outputs == null ? null : outputs.outputTar());
        throw e;
      }
      return new SandboxResult(outputs.outputTar(), outputs.reportJson(), false);
    } catch (CancellationException e) {
      throw e;
    } catch (IOException | DockerException | DockerClientException e) {
      throw infra(e);
    } catch (RuntimeException e) {
      // The Docker transport wraps socket failures in a plain RuntimeException. Anything else is a
      // programming error and must not be retried as transient.
      if (e.getCause() instanceof IOException) {
        throw infra(e);
      }
      throw e;
    } finally {
      // Cleanup runs with the interrupt flag cleared, so Docker calls are not aborted.
      boolean interrupted = Thread.interrupted();
      try {
        if (containerId != null) {
          remove(docker, containerId);
        }
        deleteQuietly(archive);
      } finally {
        if (interrupted) {
          Thread.currentThread().interrupt();
        }
      }
    }
  }

  static SandboxInfraException infra(Exception cause) {
    return new SandboxInfraException("sandbox run failed on the Docker daemon: " + cause, cause);
  }

  /** Waits for the container to stop. Returns true on timeout. Kills it on timeout or cancel. */
  static boolean awaitExit(
      DockerClient docker, String containerId, Duration timeout, CancellationToken token) {
    long deadline = System.nanoTime() + timeout.toNanos();
    try {
      while (Boolean.TRUE.equals(
          docker.inspectContainerCmd(containerId).exec().getState().getRunning())) {
        if (token.isCancelled()) {
          kill(docker, containerId);
          throw new CancellationException("sandbox run cancelled");
        }
        if (System.nanoTime() >= deadline) {
          kill(docker, containerId);
          return true;
        }
        Thread.sleep(POLL.toMillis());
      }
      return false;
    } catch (InterruptedException e) {
      // Kill while the flag is clear, then report the interrupt to the caller.
      kill(docker, containerId);
      Thread.currentThread().interrupt();
      throw new CancellationException("interrupted while the sandbox container ran");
    }
  }

  static void kill(DockerClient docker, String containerId) {
    try {
      docker.killContainerCmd(containerId).exec();
    } catch (RuntimeException e) {
      // Usually the container already stopped; the forced removal in finally still cleans up.
      log.warn("could not kill sandbox container {}: {}", containerId, e.getMessage());
    }
  }

  String create(String image, ContainerProfile profile) {
    return createContainer(docker, properties.runtime(), image, profile);
  }

  /** Creates a stopped sandbox container under {@code runtime}. Stdin is opened only if asked. */
  static String createContainer(
      DockerClient docker, String runtime, String image, ContainerProfile profile) {
    HostConfig host =
        HostConfig.newHostConfig()
            .withRuntime(runtime)
            .withNetworkMode(profile.networkMode())
            .withReadonlyRootfs(true)
            .withTmpFs(profile.tmpfs())
            .withNanoCPUs(1_000_000_000L)
            .withMemory(1L << 30)
            .withMemorySwap(1L << 30)
            .withPidsLimit(256L)
            .withCapDrop(Capability.ALL)
            .withSecurityOpts(List.of("no-new-privileges"));
    if (profile.logDriverNone()) {
      host.withLogConfig(new LogConfig(LogConfig.LoggingType.NONE));
    }
    CreateContainerCmd cmd =
        docker
            .createContainerCmd(image)
            .withUser("10001")
            .withLabels(Map.of(LABEL_SANDBOX, "true", "emitkit.run", Ids.newUlid()))
            .withEntrypoint("/bin/sh", "-c", profile.entrypointTemplate())
            .withVolumes(new Volume(IO))
            .withHostConfig(host);
    if (!profile.env().isEmpty()) {
      cmd.withEnv(profile.env());
    }
    if (profile.stdin()) {
      cmd.withStdinOpen(true).withStdInOnce(true);
    }
    return cmd.exec().getId();
  }

  /** Writes {@code in.tar} and an {@code out/} directory that the check user can write to. */
  static void writeInputArchive(Path inputTar, Path archive) throws IOException {
    try (TarArchiveOutputStream tar = new TarArchiveOutputStream(Files.newOutputStream(archive))) {
      TarArchiveEntry input = new TarArchiveEntry("in.tar");
      input.setSize(Files.size(inputTar));
      input.setMode(0644);
      tar.putArchiveEntry(input);
      Files.copy(inputTar, tar);
      tar.closeArchiveEntry();
      // The volume root is root-owned 0755; only this 0777 directory is writable by uid 10001.
      TarArchiveEntry out = new TarArchiveEntry("out/");
      out.setMode(0777);
      tar.putArchiveEntry(out);
      tar.closeArchiveEntry();
    }
  }

  /** Size and count bounds on the untrusted output archive. */
  record OutputLimits(int maxReportBytes, long maxOutputTarBytes, int maxEntries) {}

  /** Outputs read from the archive. A null field means absent or rejected by a limit. */
  record Extracted(Path outputTar, String reportJson) {}

  /**
   * Reads {@code out/out.tar} into a temp file and {@code out/report.json} into a string. An
   * over-limit or duplicated output is missing; more entries than the limit discard both. The
   * caller owns the file.
   */
  static Extracted extractOutputs(InputStream archive, OutputLimits limits) throws IOException {
    Path outputTar = null;
    String report = null;
    Set<String> seen = new HashSet<>();
    boolean ok = false;
    try (TarArchiveInputStream tar = new TarArchiveInputStream(archive)) {
      int entries = 0;
      TarArchiveEntry entry;
      while ((entry = tar.getNextEntry()) != null) {
        if (++entries > limits.maxEntries()) {
          log.warn("sandbox output has over {} entries; discarding all", limits.maxEntries());
          return new Extracted(null, null);
        }
        String name = entry.getName();
        if (!(OUT_TAR.equals(name) || REPORT.equals(name)) || !isRegularFile(entry)) {
          continue;
        }
        if (!seen.add(name)) {
          log.warn("sandbox output {} is duplicated; treating it as missing", name);
          if (OUT_TAR.equals(name)) {
            deleteQuietly(outputTar);
            outputTar = null;
          } else {
            report = null;
          }
        } else if (OUT_TAR.equals(name)) {
          outputTar = Files.createTempFile("sandbox-out-", ".tar");
          if (!copyBounded(tar, outputTar, limits.maxOutputTarBytes())) {
            log.warn("sandbox out.tar is over the size limit; treating it as missing");
            deleteQuietly(outputTar);
            outputTar = null;
          }
        } else {
          byte[] bytes = tar.readNBytes(limits.maxReportBytes() + 1);
          if (bytes.length > limits.maxReportBytes()) {
            log.warn("sandbox report.json is over the size limit; treating it as missing");
          } else {
            report = new String(bytes, StandardCharsets.UTF_8);
          }
        }
      }
      ok = true;
      return new Extracted(outputTar, report);
    } finally {
      if (!ok) {
        deleteQuietly(outputTar);
      }
    }
  }

  /** True only for a regular file; {@code isFile()} alone also accepts symlinks and FIFOs. */
  private static boolean isRegularFile(TarArchiveEntry e) {
    return e.isFile()
        && !(e.isDirectory()
            || e.isSymbolicLink()
            || e.isLink()
            || e.isCharacterDevice()
            || e.isBlockDevice()
            || e.isFIFO());
  }

  /** Copies the current tar entry to {@code target}. Returns false if it exceeds {@code max}. */
  private static boolean copyBounded(InputStream in, Path target, long max) throws IOException {
    try (OutputStream out = Files.newOutputStream(target)) {
      byte[] buffer = new byte[64 * 1024];
      long total = 0;
      for (int n = in.read(buffer); n != -1; n = in.read(buffer)) {
        total += n;
        if (total > max) {
          return false;
        }
        out.write(buffer, 0, n);
      }
      return true;
    }
  }

  static void remove(DockerClient docker, String containerId) {
    try {
      docker.removeContainerCmd(containerId).withForce(true).withRemoveVolumes(true).exec();
    } catch (RuntimeException e) {
      log.error("could not remove sandbox container {}; the sweeper will retry", containerId, e);
    }
  }

  static void throwIfCancelled(CancellationToken token) {
    if (token.isCancelled()) {
      throw new CancellationException("sandbox run cancelled");
    }
  }

  static void deleteQuietly(Path file) {
    if (file == null) {
      return;
    }
    try {
      Files.deleteIfExists(file);
    } catch (IOException e) {
      log.warn("could not delete temp file {}", file, e);
    }
  }
}
