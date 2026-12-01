# PUB-05 · PyPI publisher

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add a PyPI publisher to the publish worker. It builds the Python SDK's sdist and wheel and uploads them with twine, using a config file on tmpfs.

**Lane:** WRK · **Depends on:** [PUB-04](PUB-04-publish-worker-npm.md) · **Size budget:** ~400 changed lines (hard limit 1000) · **Branch:** `ticket/pub-05`

**Spec:** v2 §6.4 (Execution, Idempotency), §11 (pypiserver, log capture) · **Flag:** `DIRECT_PUBLISH` (same reasoning as PUB-04)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/PypiPublisher.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/publish/PypiPublisherTest.java` (unit), `PypiPublisherIT.java` (Testcontainers pypiserver, contains `pypiToken_neverLogged`)

## Interfaces

- **Consumes:** `RegistryPublisher`, `PublishOutcome`, `PublishTarget`, `PermanentPublishException`, `PublishRegistryProperties` (`emitkit.publish.registries.pypi.url` and `.project-url`), `PublishSecrets` (PUB-04, PUB-01); `PublishSandboxRunner` and the `emitkit/publisher` image with `build`, `setuptools`, `wheel` and `twine` (PUB-03); the `PublishJobRunner` registry lookup by `PublishRegistry` and the package loader (PUB-04), which reads the Python package from `{outputDir}sdk/python/` at the tag.
- **Produces:**
  - `PypiPublisher implements RegistryPublisher`, `registry() == PublishRegistry.PYPI`, a `@Component`.
  - **Credential file:** `pypirc`, delivered as `/run/publish/.pypirc` on the tmpfs (never an env var; no `TWINE_PASSWORD`). It has `[distutils]` / `index-servers = pypi`, then `[pypi]` with `repository = <pypi.url>`, `username = __token__` and `password = <token>`. The sandbox sets the mode (0600).
  - **Command:** `python -m build --sdist --wheel --no-isolation --outdir /work/dist . && twine upload --non-interactive --config-file /run/publish/.pypirc --repository pypi /work/dist/*`. The generated package builds with hatchling (`pyproject.toml`: `build-backend = "hatchling.build"`), so the publisher image carries `hatchling` for `--no-isolation`; PUB-03's image lists it next to `build` and `setuptools`. The version in `pyproject.toml` must equal the job's version, else `PermanentPublishException` (checked by the runner before the sandbox, as for npm).
  - **classify:** exit 0 → `SUCCEEDED`, with `registry_url = <pypi.project-url><name>/<version>/`. Output that contains `File already exists` (twine prints `HTTPError: 400 Bad Request ... File already exists`) → `SKIPPED`. Anything else (401/403 included) → `FAILED`. Output is already redacted.

## Tasks

### Task 1: PypiPublisher unit behaviour

- [ ] **Step 1: Write the failing test** (`PypiPublisherTest`)

```java
@Test void command_buildsWithNoIsolation_thenUploadsFromDist() { }
@Test void command_usesConfigFileOnTmpfs_notEnvVars() { }    // no TWINE_PASSWORD, no token in command
@Test void credentialFiles_pypircHasTokenUnderUsername__token__() { }
@Test void classify_400FileExists_isSkipped() { }
@Test void classify_exit0_isSucceeded() { }
@Test void classify_otherError_isFailed() { }
@Test void classify_403Forbidden_isFailed_notSkipped() { }
@Test void credentialFiles_pypircUsesConfiguredRepositoryUrl() { }  // a pypiserver URL from emitkit.publish.registries.pypi.url ends up in [pypi] repository
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PypiPublisherTest*'`

- [ ] **Step 3: Implement** `PypiPublisher` per Produces. Package directory: `sdk/python` under the target's package directory, loaded the same way as the npm package in PUB-04.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(worker): PyPI publisher build and upload"`

### Task 2: pypiserver IT and log capture

- [ ] **Step 1: Write the failing test** (`PypiPublisherIT`, pypiserver under Testcontainers with an htpasswd file so the token is actually checked, attached with alias `pypiserver` to the sandbox daemon's `emitkit-publish` network; the proxy runs with PUB-03's e2e overlay so `pypiserver` is a plain-HTTP host on port 8080; `emitkit.publish.registries.pypi.url=http://pypiserver:8080/`; skipped when no Docker daemon)

```java
private static final String TOKEN = "pypi-T0K3N_UNIQUE_4b7d";

@Test void upload_toPypiserver_succeeds() { }
@Test void secondUpload_sameVersion_skipped() { }             // 400 File already exists → SKIPPED
@Test void wrongToken_failed_notSkipped() { }
@Test void pypiToken_neverLogged() {
  // ListAppender on the root logger (pattern from WRK07SyntaxCheckTest)
  // assert: TOKEN (and its Base64) appears in no log event (message, arguments, MDC, throwables), no publish_jobs row, no log artifact,
  //   and not in the container's Env/Cmd/Entrypoint/Binds while it runs (docker inspect)
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*PypiPublisherIT*'`

- [ ] **Step 3: Implement** any remaining gaps: the pypiserver test configuration, and the test's allowlist override for the pypiserver alias. Do not change production code to fit the test.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "test(worker): pypiserver publish IT and token log capture"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-05`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start (E2E-01 uses the PyPI publisher).
- [ ] PR description notes that publishing runs in the `emitkit/publisher` image (PUB-03), which must carry `build`, `setuptools`, `wheel`, `hatchling` and `twine`; the check toolchain image (`emitkit/toolchain`) is not used and has none of them.
