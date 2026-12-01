# PUB-03 · Egress-restricted publish sandbox

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Run registry publish commands in a sandbox container that can reach only allowlisted registry hosts through a Squid proxy, and that holds its credentials on tmpfs and nowhere else.

**Lane:** SBX · **Depends on:** — · **Size budget:** ~650 changed lines (the publisher image and the allowlist script are part of it; trim test boilerplate before asking for a split) (hard limit 1000) · **Branch:** `ticket/pub-03`

**Spec:** v2 §6.4 (Execution), §11 (publishing tests) · **Flag:** none. This is infrastructure. It runs only for `publish.jobs` messages, and those exist only when `DIRECT_PUBLISH` is on.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `deploy/sandbox/publish-egress/overlay.d/00-none.conf`, `deploy/sandbox/publish-egress/docker-compose.yml`, `deploy/sandbox/publish-egress/docker-compose.e2e.yml` (overlay), `deploy/sandbox/publish-egress/squid.conf`, `deploy/sandbox/publish-egress/render-allowlist.sh`, `deploy/sandbox/publish-egress/test.sh`
- Create: `deploy/docker/publisher/Dockerfile`, `deploy/docker/publisher/VERSION`, `deploy/docker/publisher/test.sh` (the image the publish containers run; see Interfaces)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/PublishSandboxRunner.java`, `PublishSandboxProperties.java`, `PublishSandboxRequest.java`, `PublishSandboxResult.java`, `SecretRedactor.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/DockerSandboxRunner.java` (container spec becomes a parameter; the default is unchanged)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxConfig.java` (publish runner bean, `PublishSandboxProperties`)
- Modify: `deploy/compose/docker-compose.prod.yml` (worker env: the publish network, proxy URL and image)
- Modify: `.github/workflows/` job that builds the toolchain image (add the publisher image build and `deploy/docker/publisher/test.sh`); find it with `grep -rl toolchain .github/workflows`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/sandbox/PublishSandboxRunnerIT.java`, `SecretRedactorTest.java`, `PublishSandboxRequestTest.java`, `DockerSandboxRunnerTest.java` (profile cases)

## Interfaces

- **Consumes:** `SandboxProperties` (`runtime`, `dockerHost`, `timeout`, bound to `emitkit.sandbox.*`), `SandboxSweeper.MAX_RUN` (a request timeout must be under it) and its `emitkit.sandbox=true` label sweep, `CancellationToken`, `SandboxInfraException`, the docker-java `DockerClient` bean from `SandboxConfig`.
- **Produces:**
  - **Network and proxy** (on the sandbox daemon, created by `deploy/sandbox/publish-egress/docker-compose.yml`):
    - Network `emitkit-publish`, `internal: true`, so there is no default route and no DNS beyond container names.
    - Container `emitkit-publish-proxy` (Squid, image pinned to an exact tag), attached to `emitkit-publish` and to a normal bridge `publish-egress`.
    - **Allowlist, rendered from config.** `render-allowlist.sh` (run by the proxy entrypoint) reads `PUBLISH_ALLOWLIST` (default `registry.npmjs.org upload.pypi.org pypi.org files.pythonhosted.org central.sonatype.com repo1.maven.org`; `files.pythonhosted.org` is where pip downloads build requirements) and writes `/etc/squid/allowlist.conf` (`acl allowed_hosts dstdomain <host>...`), and reads `PUBLISH_PLAIN_HTTP_HOSTS` (default empty) and `PUBLISH_PLAIN_HTTP_PORTS` (default `80 4873 8080`) and writes `/etc/squid/plain.conf` (`acl plain_hosts dstdomain <host>...` and `acl plain_ports port <port>...`; when no host is given it writes `acl plain_hosts dstdomain .invalid` so the rule can never match). The registry base URLs are configurable per registry (`emitkit.publish.registries.{npm,pypi,maven-central}.url`, defined in PUB-04 with the public hosts as defaults); PUB-04 owns a test that every default registry host is in this default allowlist, so the two cannot drift.
    - **`squid.conf` is static** and only includes the two generated files, in this order:
      ```
      http_port 3128
      acl SSL_ports port 443
      acl CONNECT method CONNECT
      acl private dst 0.0.0.0/8 10.0.0.0/8 100.64.0.0/10 127.0.0.0/8 169.254.0.0/16 172.16.0.0/12 192.168.0.0/16 ::1 fc00::/7 fe80::/10
      include /etc/squid/allowlist.conf
      include /etc/squid/plain.conf
      include /etc/squid/overlay.d/*.conf
      http_access allow plain_hosts plain_ports !CONNECT
      http_access deny private
      http_access allow CONNECT SSL_ports allowed_hosts
      http_access deny all
      cache deny all
      access_log stdio:/dev/stdout
      ```
      Production therefore allows only `CONNECT` on port 443 to the allowlisted names, and never to a private address (an allowlisted name that resolves to a private IP is refused; this also stops the proxy from reaching the host's other networks). There is no TLS interception and no test CA.
    - **Overlay hook:** `include /etc/squid/overlay.d/*.conf` sits before the first `http_access` line, so an overlay file may add `acl` lines and `http_access allow` lines for its own hosts (it cannot remove the final `deny all`). The compose file mounts `./overlay.d` (a directory holding one comment-only `00-none.conf`, so the glob always matches) read-only at `/etc/squid/overlay.d`. E2E-01 ships its own `squid.e2e.conf` and mounts it into that directory from its compose overlay; nothing in the prod stack mounts anything else there.
    - **E2E overlay** `docker-compose.e2e.yml` (used by this ticket's own tests; E2E-01 may use it or its own `squid.e2e.conf`): sets `PUBLISH_PLAIN_HTTP_HOSTS` to the mock registry aliases (E2E-01 names them: `verdaccio`, `pypiserver`, `maven-mock`) and nothing else; plain HTTP is allowed to those hosts only, on `PUBLISH_PLAIN_HTTP_PORTS`. The overlay is never part of the prod stack.
  - **Config** `emitkit.publish.sandbox.*` (`PublishSandboxProperties`): `network` (default empty; the runner bean fails startup when it is empty and `emitkit.publish.sandbox.enabled` is true), `proxyUrl` (default `http://emitkit-publish-proxy:3128`), `image` (default `emitkit/publisher:{deploy/docker/publisher/VERSION}`), `timeout` (default `5m`, must be under `SandboxSweeper.MAX_RUN`), `maxConcurrent` (default 2), `maxOutputBytes` (default 1048576). The runner bean exists only when `emitkit.publish.sandbox.enabled=true` (default false), so a worker without the publish stack starts as before.
  - **Publisher image `emitkit/publisher`** (`deploy/docker/publisher/Dockerfile`; no earlier ticket builds it, and the check toolchain image has no npm, pip, gradle, gpg, zip or curl): pinned base images, user 10001, no package manager left after the build. Contents: Node 20 with `npm`; Python 3.12 with `build`, `setuptools`, `wheel`, `hatchling` (the generated Python SDK declares `build-backend = "hatchling.build"`, and PUB-05 builds with `--no-isolation`), `twine`; Temurin JDK 21 with Gradle (pinned, used by PUB-06); the JDK `jar` tool (it is in the JDK), `gpg`, `zip`, `curl`, `tar`, `sha1sum`/`md5sum`/`sha256sum` (coreutils). It has no .NET (v2 has no NuGet publish target). `VERSION` file holds the tag (`1`); E2E-01 and CI build it with `docker build -t emitkit/publisher:1 deploy/docker/publisher` (the build context is that directory, no files outside it); CI pushes `ghcr.io/<owner>/emitkit-publisher:<VERSION>` next to the toolchain image. `test.sh` runs each tool's `--version` under `--read-only --user 10001`.
  - **Runner:**
    ```java
    public record PublishSandboxRequest(
        String image,                 // null uses the property
        Path inputTar,                // package files; copied to /work/in.tar via /io, as in DockerSandboxRunner
        byte[] credentialsTar,        // tar of the config files (.npmrc, .pypirc, GPG bundle); lives in memory only
        List<String> secretValues,    // exact values to mask in output
        String command,               // run in /work after the credentials are unpacked
        Duration timeout) {
      @Override public String toString() { return "PublishSandboxRequest[image=" + image + ", timeout=" + timeout + "]"; } // never prints secrets
    }
    public record PublishSandboxResult(int exitCode, String output /* redacted, capped */, boolean timedOut) {}
    public class PublishSandboxRunner { public PublishSandboxResult run(PublishSandboxRequest req, CancellationToken token) {…} }
    ```
  - **Container spec** (every publish container): `networkMode` = `emitkit.publish.sandbox.network`; env `HTTPS_PROXY`, `HTTP_PROXY`, `https_proxy`, `http_proxy` = `proxyUrl`, and `JAVA_TOOL_OPTIONS=-Dhttps.proxyHost=<proxy host> -Dhttps.proxyPort=<proxy port> -Dhttp.proxyHost=<proxy host> -Dhttp.proxyPort=<proxy port>` (the JVM, so Gradle and Maven, ignores `HTTPS_PROXY`); `NO_PROXY` unset; `readonlyRootfs(true)`; tmpfs `/work` (`rw,size=512m,uid=10001`) and `/run/publish` (`rw,noexec,nosuid,nodev,size=1m,uid=10001,gid=10001,mode=0700`); `withRuntime(emitkit.sandbox.runtime)`; `capDrop ALL`; `no-new-privileges`; 1 CPU, 1 GiB memory and swap, 256 pids (as the check container); labels `emitkit.sandbox=true`, `emitkit.run=<ulid>`; `withStdinOpen(true)` and `withStdInOnce(true)`; no bind mounts and no environment variable that holds a secret.
  - **Credentials path:** the runner attaches stdin before starting the container (waiting for the attach callback's `onStart`), starts it, writes `credentialsTar` to the stream and closes it. The entrypoint is `sh -c 'cp /io/in.tar /work/in.tar && tar -xf - -C /run/publish && chmod -R go-rwx /run/publish && cd /work && tar -xf /work/in.tar && <command>; rc=$?; exit $rc'`; credentials are never part of the command line, the environment, a volume or the host disk. A failure to write stdin kills the container and surfaces as `SandboxInfraException`.
  - **Output:** read from `logContainerCmd` (stdout and stderr) after the container has exited, capped at `maxOutputBytes` (a final line `[output truncated]` is added when cut). `SecretRedactor.redact(output, secretValues)` runs before the result leaves the runner: it replaces each non-blank secret value with `****`, longest first; for a multi-line value (a GPG key) it also masks every line of 8 or more characters; and it masks the Base64 form of each value (npm can write `_auth`). No secret or credential byte is ever logged, thrown in an exception message, or kept in a field after `run` returns; the runner logs only the container id and the exit code.
  - **Removal on every path:** the container is force-removed (with its volumes, so `/io` goes too) in a `finally` that also covers: normal exit, non-zero exit, timeout (killed first), cancellation, an exception while attaching or writing stdin, and a thread interrupt (the interrupt flag is cleared for the cleanup and restored, as `DockerSandboxRunner` does). `SandboxSweeper` removes a container the worker could not (its label is on every publish container); the tmpfs, with the credentials, disappears with the container.

## Tasks

### Task 1: Proxy compose, allowlist rendering and the e2e overlay

- [ ] **Step 1: Write the failing check** (`deploy/sandbox/publish-egress/test.sh`, runs on the sandbox daemon or any Docker host; it starts the stack, uses a throw-away `curlimages/curl`-style client container attached to `emitkit-publish` only, and tears everything down)

  ```bash
  # expectations
  # 1. squid -k parse succeeds for the default render and for the e2e overlay render
  # 2. client on emitkit-publish only: `curl -x http://emitkit-publish-proxy:3128 https://example.org` → HTTP 403 from the proxy (not allowlisted)
  # 3. `curl -x ... https://registry.npmjs.org` → NOT 403 (200 tunnel, or 503 when the daemon has no internet): the allowlist is honoured
  # 4. `curl --noproxy '*' https://1.1.1.1` from the client → fails: no route out of the internal network
  # 5. with the e2e overlay and a plain-http alias host `plainmock:8080`: `curl -x ... http://plainmock:8080/` → 200; `http://other:8080/` → 403; `CONNECT plainmock:443` → 403
  # 6. `curl -x ... http://registry.npmjs.org/` (plain http to an allowlisted host) → 403; `CONNECT registry.npmjs.org:8443` → 403
  # 6b. a file dropped into overlay.d that allows plain http to `extramock:8080` is honoured after `squid -k reconfigure`; an overlay line cannot make `example.org` reachable over CONNECT unless it says so
  # 7. an allowlisted name resolved to a private address (add a host alias `registry.npmjs.org` → 10.0.0.5 via --add-host on the proxy in the test) → 403
  ```

- [ ] **Step 2: Run it — expect FAIL**: `deploy/sandbox/publish-egress/test.sh` (compose file missing).

- [ ] **Step 3: Implement**
  - `docker-compose.yml`: service `proxy` with `container_name: emitkit-publish-proxy`, the pinned Squid image, `networks: [emitkit-publish, publish-egress]`, environment `PUBLISH_ALLOWLIST` and `PUBLISH_PLAIN_HTTP_HOSTS`/`PUBLISH_PLAIN_HTTP_PORTS` (defaults as in Interfaces), `entrypoint: ["sh","-c","/render-allowlist.sh && exec squid -N -f /etc/squid/squid.conf"]`, `squid.conf` and the script mounted read-only. Top-level networks `emitkit-publish: {name: emitkit-publish, internal: true}` and `publish-egress: {name: publish-egress}`.
  - `docker-compose.e2e.yml`: overrides only the `PUBLISH_PLAIN_HTTP_HOSTS` environment of the `proxy` service.
  - `render-allowlist.sh`: POSIX sh, fails on a host containing anything but `[A-Za-z0-9.-]` (no injection into the Squid config), writes the two files.
  - `deploy/compose/docker-compose.prod.yml`, worker environment: `EMITKIT_PUBLISH_SANDBOX_ENABLED: "true"`, `EMITKIT_PUBLISH_SANDBOX_NETWORK: emitkit-publish`, `EMITKIT_PUBLISH_SANDBOX_PROXY_URL: http://emitkit-publish-proxy:3128`, `EMITKIT_PUBLISH_SANDBOX_IMAGE` (default from the publisher `VERSION`).
  - Start command, documented in the file header: `DOCKER_HOST=unix:///run/emitkit-sandbox/docker.sock docker compose -f deploy/sandbox/publish-egress/docker-compose.yml up -d`.

- [ ] **Step 4: Run it — expect PASS**: `deploy/sandbox/publish-egress/test.sh` exits 0.

- [ ] **Step 5: Commit** — `git commit -m "feat(sandbox): egress proxy compose for publish containers"`

### Task 2: Make the container spec a parameter of DockerSandboxRunner

- [ ] **Step 1: Write the failing test** (`DockerSandboxRunnerTest`, existing class; it builds the runner with a mocked `DockerClient`)

```java
@Test void checkProfile_createCommandUnchanged() { }
  // network "none", readonly rootfs, tmpfs /work only, 1 CPU, 1 GiB, 256 pids, capDrop ALL, no env, no stdin; same as before the refactor
@Test void customProfile_networkEnvTmpfsAndStdinApplied() { }
@Test void customProfile_stillRemovesContainerOnFailure() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*DockerSandboxRunnerTest*'`

- [ ] **Step 3: Implement**
  - Add package-private `record ContainerProfile(String networkMode, Map<String,String> tmpfs, List<String> env, boolean stdin, String entrypointTemplate)` with `static ContainerProfile check(SandboxProperties)` returning today's values.
  - `DockerSandboxRunner.create(image, profile)` builds from the profile. `execute` keeps its cleanup `finally`. The check path must not change; `DockerSandboxRunnerIT` still passes.

- [ ] **Step 4: Run it — expect PASS** (same command, plus `DockerSandboxRunnerIT` when a Docker host is available)

- [ ] **Step 5: Commit** — `git commit -m "refactor(sandbox): container profile parameter for DockerSandboxRunner"`

### Task 3: SecretRedactor and request hygiene

- [ ] **Step 1: Write the failing test**

```java
// SecretRedactorTest
@Test void masksEachSecretValue_longestFirst() { }           // "abc" and "abcdef": "abcdef" becomes ****, not ****def
@Test void masksEveryLongLineOfAMultilineKey() { }           // a 5-line PEM: each line of 8+ chars is masked
@Test void masksBase64FormOfValue() { }
@Test void blankAndNullSecretsIgnored() { }                  // "" must not turn every character into ****
@Test void outputWithoutSecrets_unchanged() { }
// PublishSandboxRequestTest
@Test void toString_containsNoSecretOrCredentialBytes() { }
```

- [ ] **Step 2: Run it — expect FAIL**: `cd backend && ./gradlew :worker-app:test --tests '*SecretRedactorTest*' --tests '*PublishSandboxRequestTest*'`

- [ ] **Step 3: Implement** `SecretRedactor` (pure static `redact(String, List<String>)`) and the `toString` override above.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(sandbox): secret redaction for publish output"`

### Task 4: PublishSandboxRunner and its IT

- [ ] **Step 1: Write the failing test** (`PublishSandboxRunnerIT`, same pattern as `DockerSandboxRunnerIT`: the daemon named by `sandbox.docker-host`, a small test image built in `@BeforeAll`, Squid started from the Task 1 compose with the e2e overlay so a plain-HTTP WireMock alias is reachable through it)

```java
@Test void plainHostOnOverlay_reachableThroughProxy() { }
@Test void hostNotOnAllowlist_refusedByProxy() { }             // the command's curl gets 403 and exits non-zero; exitCode != 0
@Test void noRouteOutsideProxy() { }                           // curl --noproxy '*' to a public IP fails
@Test void javaToolOptionsCarryTheProxy() { }                  // command `echo $JAVA_TOOL_OPTIONS` shows the host and port
@Test void credentialsFile_readableInsideRun_modeGoRwxCleared() { }   // `stat -c %a /run/publish/.npmrc` prints 600 or 400; dir 700
@Test void credentialsFile_absentAfterRun_noContainerLeft() { }       // docker ps -a --filter label=emitkit.sandbox=true is empty
@Test void credentials_notInContainerConfig() {
  // while the container runs (command `sleep 5`), docker inspect: Config.Env, Config.Cmd, Config.Entrypoint, HostConfig.Binds,
  // Mounts and Labels contain neither the token nor its Base64; Config.OpenStdin and StdinOnce are true
}
@Test void credentials_neverOnHostDisk() { }                   // scan java.io.tmpdir files created during the run and the daemon's /io volume for the token → none
@Test void output_redactsSecretValues() { }                    // command echoes the token → output has **** and not the token
@Test void containerRemovedOnNonZeroExit() { }
@Test void containerRemovedOnTimeout() { }                     // command `sleep 600`, timeout 3 s → timedOut true, no container left
@Test void containerRemovedOnCancel() { }                      // token.cancel() during `sleep 600` → CancellationException, no container left
@Test void containerRemovedWhenStdinWriteFails() { }           // credentialsTar stream throws → SandboxInfraException, no container left
@Test void outputIsCapped() { }                                // command prints 3 MiB → output length <= maxOutputBytes + marker
@Test void timeoutAboveSweeperMax_rejected() { }
@Test void disabledByDefault_noRunnerBean() { }                // PublishSandboxProperties.enabled false → no PublishSandboxRunner bean (ApplicationContextRunner)
@Test void enabledWithoutNetwork_failsStartup() { }
@Test void secretNeverLogged() { }                             // ListAppender on the root logger during a run with the token in credentialsTar and secretValues: no event contains the token
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishSandboxRunnerIT*' -Dsandbox.docker-host=unix:///var/run/docker.sock` (skipped with a reason when no daemon, like `DockerSandboxRunnerIT`)

- [ ] **Step 3: Implement**
  - `PublishSandboxProperties` record bound to `emitkit.publish.sandbox`; `SandboxConfig` registers the runner `@ConditionalOnProperty("emitkit.publish.sandbox.enabled")` and validates `network` and `timeout`.
  - `PublishSandboxRunner` builds the `ContainerProfile` and drives the create, attach, start, wait, log, remove flow described under Interfaces. It reuses `DockerSandboxRunner`'s input-archive writer and exit polling (make the helpers package-private; do not copy them). Its own semaphore, `maxConcurrent`.
  - Map Docker failures to `SandboxInfraException`, as the check runner does (the worker retries those).

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(sandbox): publish sandbox runner with proxy network and tmpfs credentials"`

### Task 5: The publisher image

- [ ] **Step 1: Write the failing check**: `deploy/docker/publisher/test.sh` builds `emitkit/publisher:test`, then under `docker run --rm --read-only --user 10001 --network none` runs `npm --version`, `python -m build --version`, `python -c 'import hatchling, setuptools'`, `twine --version`, `java -version`, `jar --version`, `gradle --version`, `gpg --version`, `zip -v`, `curl --version`, `sha256sum --version` and asserts `command -v apt-get pip dpkg` finds nothing (pip is removed after install, as in the toolchain image) and `id -u` is `10001`.

- [ ] **Step 2: Run it — expect FAIL**: `deploy/docker/publisher/test.sh` (no Dockerfile).

- [ ] **Step 3: Implement** the Dockerfile as in Interfaces (multi-stage like `deploy/docker/toolchain/Dockerfile`: copy Node, the Python venv, the JDK and Gradle from pinned images; `gpg`, `zip`, `curl` from a pinned Debian stage copied with their libraries, or install them in the final stage before removing `apt`), the `VERSION` file (`1`), and the CI step that builds and tests it.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit** — `git commit -m "build(publisher): image for registry publish containers"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The check sandbox behaves exactly as before.
- [ ] The publish sandbox is unused unless `DIRECT_PUBLISH` jobs exist.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that the compose stack must be started on the sandbox daemon before the worker publishes, that the network is not created by the worker stack, and that this ticket also builds the `emitkit/publisher` image (PUB-04, PUB-05 and PUB-06 run in it).
- [ ] No credential reaches an environment variable, a bind mount, the host disk, a log line or an exception message; the container is removed on success, failure, timeout, cancel and write errors (Task 4 pins each).
