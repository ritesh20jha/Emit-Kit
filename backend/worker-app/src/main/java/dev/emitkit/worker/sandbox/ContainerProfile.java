package dev.emitkit.worker.sandbox;

import java.util.List;
import java.util.Map;

/**
 * The parts of a sandbox container that vary by use. Everything else (user, labels, /io volume,
 * runtime, read-only rootfs, limits, dropped capabilities) is common to every profile.
 *
 * <p>{@code entrypointTemplate} is the shell script run as {@code /bin/sh -c <script>}, with the
 * command already substituted in.
 */
record ContainerProfile(
    String networkMode,
    Map<String, String> tmpfs,
    List<String> env,
    boolean stdin,
    String entrypointTemplate) {

  private static final String CHECK_WRAPPER =
      "cp /io/in.tar /work/in.tar && %s; rc=$?; "
          + "cp /work/out.tar /work/report.json /io/out/ 2>/dev/null; exit $rc";

  /** The check container: no network, a 512 MiB {@code /work}, no environment, no stdin. */
  static ContainerProfile check(SandboxProperties properties) {
    return new ContainerProfile(
        "none",
        Map.of("/work", "rw,size=512m,uid=10001"),
        List.of(),
        false,
        CHECK_WRAPPER.replace("%s", properties.checkCommand()));
  }
}
