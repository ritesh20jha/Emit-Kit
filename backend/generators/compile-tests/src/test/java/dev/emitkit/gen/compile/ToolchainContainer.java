package dev.emitkit.gen.compile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static java.util.concurrent.TimeUnit.MILLISECONDS;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.emitkit.gen.core.GeneratedFile;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs the toolchain image's {@code check.sh} over generated files, the way {@code
 * deploy/docker/toolchain/test.sh} does: the input tar, {@code --network none --read-only --user
 * 10001}, and {@code report.json} read back from the bind-mounted work directory.
 */
final class ToolchainContainer {

  static final String IMAGE_PROPERTY = "emitkit.toolchain.image";
  static final String RUNTIME_PROPERTY = "emitkit.sandbox.runtime";
  private static final String DEFAULT_IMAGE = "emitkit/toolchain:test";
  private static final String DEFAULT_RUNTIME = "runc";
  // Every run gets this budget: a run with generated tests also runs the test tools after the
  // checks.
  private static final Duration TIMEOUT = Duration.ofSeconds(300);

  private final String image;
  private final String runtime;

  ToolchainContainer() {
    this(
        System.getProperty(IMAGE_PROPERTY, DEFAULT_IMAGE),
        System.getProperty(RUNTIME_PROPERTY, DEFAULT_RUNTIME));
  }

  private ToolchainContainer(String image, String runtime) {
    if (!runtime.equals("runc") && !runtime.equals("runsc")) {
      throw new IllegalArgumentException(RUNTIME_PROPERTY + " must be runc or runsc: " + runtime);
    }
    this.image = image;
    this.runtime = runtime;
  }

  /**
   * Skips the calling test class when the toolchain image is missing, or fails it when {@code
   * compile-tests.required} is true. For a class's {@code @BeforeAll}.
   */
  static void requireToolchainImage() {
    String reason = new ToolchainContainer().unavailableReason();
    if (reason == null) {
      return;
    }
    if (Boolean.getBoolean("compile-tests.required")) {
      fail("compile-tests.required=true but " + reason);
    }
    assumeTrue(false, reason);
  }

  /** Why the image cannot be used here, or {@code null} when it can. */
  String unavailableReason() {
    try {
      if (exec(List.of("docker", "image", "inspect", image), null, TIMEOUT) == 0) {
        return null;
      }
      return "toolchain image "
          + image
          + " is not available; build it with: docker build -t "
          + image
          + " deploy/docker/toolchain";
    } catch (IOException e) {
      return "docker is not available: " + e.getMessage();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return "interrupted while probing docker";
    }
  }

  /** Runs check.sh over {@code files} (repo-relative paths) for the given languages. */
  Report check(List<GeneratedFile> files, Set<String> languages) {
    return check(files, languages, Set.of());
  }

  /**
   * Runs check.sh over {@code files} for the given languages, then the test phase for {@code tests}
   * (a subset of the languages, written to tests.txt; an empty set means no test phase).
   */
  Report check(List<GeneratedFile> files, Set<String> languages, Set<String> tests) {
    try {
      return checkIn(files, languages, tests);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while running the toolchain", e);
    }
  }

  private Report checkIn(List<GeneratedFile> files, Set<String> languages, Set<String> tests)
      throws IOException, InterruptedException {
    Path dir = Files.createTempDirectory("compile-tests-");
    try {
      // The container runs as uid 10001, which must be able to write here.
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxrwxrwx"));
      writeInput(dir.resolve("in.tar"), files, languages, tests);
      Path log = dir.resolve("docker.log");
      String name = "emitkit-compile-" + UUID.randomUUID();
      int code = exec(dockerRun(name, dir, image), log, TIMEOUT);
      if (code == -1) {
        exec(List.of("docker", "rm", "-f", name), null, TIMEOUT);
        throw new IllegalStateException(
            "toolchain run timed out after " + TIMEOUT + ":\n" + read(log));
      }
      Path report = dir.resolve("report.json");
      if (!Files.isRegularFile(report)) {
        throw new IllegalStateException(
            "toolchain wrote no report.json (docker exit " + code + "):\n" + read(log));
      }
      return JsonMapper.builder().build().readValue(report.toFile(), Report.class);
    } finally {
      cleanup(dir);
    }
  }

  /**
   * Runs {@code shellScript} with {@code sh -c} in the image. {@code files} are written under the
   * work directory at their paths and {@code extraFiles} directly under it; the script's stdout and
   * stderr come back separately.
   */
  ScriptResult runScript(
      List<GeneratedFile> files, Map<String, String> extraFiles, String shellScript) {
    try {
      return runScriptIn(files, extraFiles, shellScript);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("interrupted while running the toolchain", e);
    }
  }

  private ScriptResult runScriptIn(
      List<GeneratedFile> files, Map<String, String> extraFiles, String shellScript)
      throws IOException, InterruptedException {
    Path dir = Files.createTempDirectory("compile-tests-");
    try {
      Files.setPosixFilePermissions(dir, PosixFilePermissions.fromString("rwxrwxrwx"));
      for (GeneratedFile file : files) {
        writeFile(dir, file.path(), file.content());
      }
      for (Map.Entry<String, String> extra : extraFiles.entrySet()) {
        writeFile(dir, extra.getKey(), extra.getValue());
      }
      Path stdout = dir.resolve("docker.stdout");
      Path stderr = dir.resolve("docker.stderr");
      String name = "emitkit-compile-" + UUID.randomUUID();
      int code =
          exec(
              dockerRun(name, dir, "--entrypoint", "sh", image, "-c", shellScript),
              stdout,
              stderr,
              TIMEOUT);
      String output = "stdout:\n" + read(stdout) + "stderr:\n" + read(stderr);
      if (code == -1) {
        exec(List.of("docker", "rm", "-f", name), null, TIMEOUT);
        throw new IllegalStateException(
            "toolchain run timed out after " + TIMEOUT + ":\n" + output);
      }
      String lastLine =
          read(stdout).lines().filter(line -> !line.isBlank()).reduce((a, b) -> b).orElse("");
      return new ScriptResult(code, output, lastLine);
    } finally {
      cleanup(dir);
    }
  }

  /** The {@code docker run} prefix shared by every run: no network, read-only, uid 10001. */
  private List<String> dockerRun(String name, Path dir, String... tail) {
    var command =
        new ArrayList<>(
            List.of(
                "docker",
                "run",
                "--rm",
                "--name",
                name,
                "--runtime=" + runtime,
                "--network",
                "none",
                "--read-only",
                "--user",
                "10001",
                "-v",
                dir + ":/work"));
    command.addAll(List.of(tail));
    return command;
  }

  /**
   * Writes {@code name} under {@code dir}. Directories are created rwxrwxrwx so the container's uid
   * can write into them (dist/, server.log, pid); files are world-readable.
   */
  private static void writeFile(Path dir, String name, String content) throws IOException {
    Path file = dir.resolve(name);
    List<Path> missing = new ArrayList<>();
    for (Path parent = file.getParent(); !Files.exists(parent); parent = parent.getParent()) {
      missing.add(0, parent);
    }
    for (Path created : missing) {
      Files.createDirectory(created);
      Files.setPosixFilePermissions(created, PosixFilePermissions.fromString("rwxrwxrwx"));
    }
    Files.writeString(file, content, UTF_8);
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rw-r--r--"));
  }

  /**
   * Writes the check.sh input: {@code src/<path>} per file, {@code languages.txt}, and {@code
   * tests.txt} when {@code tests} is not empty.
   */
  private static void writeInput(
      Path tar, List<GeneratedFile> files, Set<String> languages, Set<String> tests)
      throws IOException {
    try (var out = new TarArchiveOutputStream(Files.newOutputStream(tar))) {
      out.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
      for (GeneratedFile file : files) {
        putEntry(out, "src/" + file.path(), file.content().getBytes(UTF_8));
      }
      putEntry(out, "languages.txt", lines(languages));
      if (!tests.isEmpty()) {
        putEntry(out, "tests.txt", lines(tests));
      }
      out.finish();
    }
  }

  private static byte[] lines(Set<String> names) {
    return (String.join("\n", names) + "\n").getBytes(UTF_8);
  }

  private static void putEntry(TarArchiveOutputStream out, String name, byte[] bytes)
      throws IOException {
    var entry = new TarArchiveEntry(name);
    entry.setSize(bytes.length);
    out.putArchiveEntry(entry);
    out.write(bytes);
    out.closeArchiveEntry();
  }

  /**
   * Files the container wrote belong to uid 10001, which the host user cannot delete. Clear them as
   * root inside the image first (as test.sh does), then remove the directory on the host.
   */
  private void cleanup(Path dir) throws IOException, InterruptedException {
    exec(
        List.of(
            "docker",
            "run",
            "--rm",
            "--user",
            "0",
            "--network",
            "none",
            "-v",
            dir + ":/w",
            "--entrypoint",
            "sh",
            image,
            "-c",
            "rm -rf /w/* /w/.[!.]*"),
        null,
        TIMEOUT);
    try (Stream<Path> paths = Files.walk(dir)) {
      for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
        Files.deleteIfExists(path);
      }
    }
  }

  /** Runs a command with stdout and stderr sent to {@code log} (or discarded); -1 on timeout. */
  private static int exec(List<String> command, Path log, Duration timeout)
      throws IOException, InterruptedException {
    return exec(command, log, null, timeout);
  }

  /**
   * Runs a command with stdout sent to {@code stdout} and stderr to {@code stderr}; a null file
   * discards that stream, and a null {@code stderr} merges stderr into stdout. -1 on timeout.
   */
  private static int exec(List<String> command, Path stdout, Path stderr, Duration timeout)
      throws IOException, InterruptedException {
    var builder = new ProcessBuilder(command);
    builder.redirectOutput(redirect(stdout));
    if (stderr == null) {
      builder.redirectErrorStream(true);
    } else {
      builder.redirectError(redirect(stderr));
    }
    Process process = builder.start();
    if (!process.waitFor(timeout.toMillis(), MILLISECONDS)) {
      process.destroyForcibly();
      return -1;
    }
    return process.exitValue();
  }

  private static ProcessBuilder.Redirect redirect(Path file) {
    return file == null
        ? ProcessBuilder.Redirect.DISCARD
        : ProcessBuilder.Redirect.to(file.toFile());
  }

  private static String read(Path log) throws IOException {
    return log != null && Files.exists(log) ? Files.readString(log, UTF_8) : "";
  }

  /** The parsed report.json written by check.sh. */
  record Report(List<Result> results) {}

  /** One tool run in one directory. */
  record Result(String tool, String dir, int exitCode, String output) {}

  /** A script's exit code, its stdout then stderr, and the last non-empty line of its stdout. */
  record ScriptResult(int exitCode, String output, String stdoutLastLine) {}
}
