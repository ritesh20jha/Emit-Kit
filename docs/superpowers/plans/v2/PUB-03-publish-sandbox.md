# PUB-03 · Egress-restricted publish sandbox

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Run registry publish commands in a sandbox container that can reach only allowlisted registry hosts through a Squid proxy, and that holds its credentials on tmpfs and nowhere else.

**Lane:** SBX · **Depends on:** — · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/pub-03`

**Spec:** v2 §6.4 (Execution), §11 (publishing tests) · **Flag:** none. This is infrastructure. It runs only for `publish.jobs` messages, and those exist only when `DIRECT_PUBLISH` is on.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `deploy/sandbox/publish-egress/docker-compose.yml`, `deploy/sandbox/publish-egress/squid.conf`
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/PublishSandboxRunner.java`, `PublishSandboxProperties.java`, `PublishSandboxRequest.java`, `PublishSandboxResult.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/DockerSandboxRunner.java` (container spec becomes a parameter; the default is unchanged)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/sandbox/SandboxConfig.java` (publish runner bean)
- Modify: `deploy/compose/docker-compose.prod.yml` (worker env: the publish network and proxy URL)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/sandbox/PublishSandboxRunnerIT.java`, `DockerSandboxRunnerTest.java` (profile case)

## Interfaces

- **Consumes:** `SandboxProperties` (`runtime`, `timeout` bound to `emitkit.sandbox.*`), `SandboxSweeper.MAX_RUN`, `SandboxSweeper` label `emitkit.sandbox=true`, `CancellationToken`, `SandboxInfraException`.
- **Produces:**
  - **Network and proxy** (on the sandbox daemon, created by `deploy/sandbox/publish-egress/docker-compose.yml`):
    - Network `emitkit-publish`, `internal: true`, so no default route.
    - Container `emitkit-publish-proxy` (Squid, pinned tag), attached to `emitkit-publish` and to a normal bridge `publish-egress`.
    - Allowlist, default: `registry.npmjs.org upload.pypi.org pypi.org central.sonatype.com repo1.maven.org`. The compose file reads it from `PUBLISH_ALLOWLIST`, so tests can add hosts. Anything else gets 403 from the proxy.
    - Only `CONNECT` to port 443 is allowed.
  - **Config** `emitkit.publish.sandbox.*` (`PublishSandboxProperties`): `network` (default empty; the runner refuses to start when it is empty), `proxyUrl` (default `http://emitkit-publish-proxy:3128`), `image` (default `emitkit/toolchain:1`), `timeout` (default `5m`, must be under `SandboxSweeper.MAX_RUN`).
  - **Runner:**
    ```java
    public record PublishSandboxRequest(
        String image,                 // null uses the property
        Path inputTar,                // package files, copied to /work/in.tar via /io, as in DockerSandboxRunner
        byte[] credentialsTar,        // tar of the config files (.npmrc, .pypirc, GPG bundle); never written to disk on the host
        List<String> secretValues,    // exact values to mask in output
        String command,               // run in /work after the credentials are unpacked
        Duration timeout) {}
    public record PublishSandboxResult(int exitCode, String output /* redacted */, boolean timedOut) {}
    public class PublishSandboxRunner { public PublishSandboxResult run(PublishSandboxRequest req, CancellationToken token) {…} }
    ```
  - **Container spec** (all publish containers): `networkMode` = `emitkit.publish.sandbox.network`; env `HTTPS_PROXY` and `HTTP_PROXY` = `proxyUrl`, `NO_PROXY` unset; `readonlyRootfs(true)`; tmpfs `/work` (512m, uid 10001) and `/run/publish` (`rw,noexec,nosuid,nodev,size=1m,uid=10001,gid=10001,mode=0700`); `withRuntime(emitkit.sandbox.runtime)`; `capDrop ALL`; `no-new-privileges`; labels `emitkit.sandbox=true`, `emitkit.run`; `StdinOpen` plus `StdinOnce` so the credentials arrive on stdin.
  - **Credentials path:** the host attaches stdin, writes `credentialsTar`, and closes it. The container command is `sh -c 'tar -xf - -C /run/publish && chmod -R go-rwx /run/publish && cd /work && tar -xf /work/in.tar && <command>'`. The container is removed in `finally`, which also removes the tmpfs.
  - **Output:** stdout and stderr captured from the attach stream. Every `secretValues` entry is replaced with `****` before the result is returned.

## Tasks

### Task 1: Proxy compose and allowlist

- [ ] **Step 1: Write the failing check**

  ```bash
  docker compose -f deploy/sandbox/publish-egress/docker-compose.yml config -q   # expect: fails, file missing
  ```

- [ ] **Step 2: Run it — expect FAIL** (command above)

- [ ] **Step 3: Implement**
  - `docker-compose.yml`: service `proxy` with `container_name: emitkit-publish-proxy`, image `ubuntu/squid` at a pinned tag, `networks: [emitkit-publish, publish-egress]`, environment `PUBLISH_ALLOWLIST`. Entrypoint writes `acl allowed_hosts dstdomain $$PUBLISH_ALLOWLIST` to `/etc/squid/allowlist.conf`, then runs `squid -N -f /etc/squid/squid.conf`.
  - Top-level networks: `emitkit-publish: {name: emitkit-publish, internal: true}` and `publish-egress: {name: publish-egress}`.
  - `squid.conf`: `http_port 3128`, `acl SSL_ports port 443`, `acl CONNECT method CONNECT`, `include /etc/squid/allowlist.conf`, `http_access allow CONNECT SSL_ports allowed_hosts`, `http_access deny all`, `cache deny all`, `access_log stdio:/dev/stdout`.
  - Run it on the sandbox daemon: `DOCKER_HOST=unix:///run/emitkit-sandbox/docker.sock docker compose -f deploy/sandbox/publish-egress/docker-compose.yml up -d`.
  - `deploy/compose/docker-compose.prod.yml`, worker environment: add `EMITKIT_PUBLISH_SANDBOX_NETWORK: emitkit-publish` and `EMITKIT_PUBLISH_SANDBOX_PROXY_URL: http://emitkit-publish-proxy:3128`.

- [ ] **Step 4: Run it — expect PASS**: `docker compose -f deploy/sandbox/publish-egress/docker-compose.yml config -q` exits 0.

- [ ] **Step 5: Commit** — `git commit -m "feat(sandbox): egress proxy compose for publish containers"`

### Task 2: Make the container spec a parameter of DockerSandboxRunner

- [ ] **Step 1: Write the failing test**

```java
@Test void checkProfile_hostConfigUnchanged() { }
  // the default profile produces the same HostConfig as before: network none, readonly rootfs, tmpfs /work only
@Test void customProfile_networkAndTmpfsApplied() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*DockerSandboxRunnerTest*'`

- [ ] **Step 3: Implement**
  - Add package-private `record ContainerProfile(String networkMode, Map<String,String> tmpfs, List<String> env, boolean stdin)` with `static ContainerProfile check(SandboxProperties)` returning today's values (`none`, `/work` only, no env, no stdin).
  - `DockerSandboxRunner.create(image)` takes the profile. Behaviour for the check path must not change.

- [ ] **Step 4: Run it — expect PASS** (same command, plus `DockerSandboxRunnerIT` on a Docker host when available)

- [ ] **Step 5: Commit** — `git commit -m "refactor(sandbox): container profile parameter for DockerSandboxRunner"`

### Task 3: PublishSandboxRunner, redaction, and IT

- [ ] **Step 1: Write the failing test** (`PublishSandboxRunnerIT`, runs on the daemon named by `sandbox.docker-host`, with a WireMock container as the "allowlisted" host, Squid on `emitkit-publish` allowing that alias)

```java
@Test void allowlistedHost_reachableThroughProxy() { }
@Test void otherHost_refused() { }                // proxy returns 403, curl exit non-zero
@Test void credentialsFile_absentAfterRun() { }   // no container left; /run/publish gone with the tmpfs
@Test void credentials_neverOnHostDisk() { }      // scan the runner's temp dir and the /io volume for the secret bytes → none
@Test void output_redactsSecretValues() { }       // command echoes the token → output contains ****
@Test void noNetworkConfigured_failsFast() { }    // empty emitkit.publish.sandbox.network → IllegalStateException at startup
@Test void timeoutAboveSweeperMax_rejected() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PublishSandboxRunnerIT*' -Dsandbox.docker-host=unix:///var/run/docker.sock`

- [ ] **Step 3: Implement**
  - `PublishSandboxProperties` record bound to `emitkit.publish.sandbox`, registered in `SandboxConfig`.
  - `PublishSandboxRunner` builds the profile from the properties and the request. It attaches stdin before start and writes `credentialsTar`, then closes it. It captures output through an attach callback, redacts `secretValues` (longest first), and returns the result. It reuses the `DockerSandboxRunner` I/O path for `inputTar`.
  - Uses its own semaphore (`emitkit.publish.sandbox.max-concurrent`, default 2), separate from the check pool.
  - Map Docker failures to `SandboxInfraException`, as the check runner does.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(sandbox): publish sandbox runner with proxy network and tmpfs credentials"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The check sandbox behaves exactly as before.
- [ ] The publish sandbox is unused unless `DIRECT_PUBLISH` jobs exist.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that the compose stack must be started on the sandbox daemon before the worker publishes. The network is not created by the worker stack.
