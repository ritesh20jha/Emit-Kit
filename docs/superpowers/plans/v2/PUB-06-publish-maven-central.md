# PUB-06 · Maven Central publisher (Java + Kotlin)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish a generated Java or Kotlin SDK to Maven Central through the Central Portal. The build, GPG signing, bundle and upload all run inside the publish sandbox, with the signing key and token kept on tmpfs.

**Lane:** WRK · **Depends on:** [PUB-04](PUB-04-publish-worker-npm.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/pub-06`

**Spec:** v2 §6.4 (Credentials, Execution, Idempotency), §11 (Maven Central mocked with WireMock; log-capture assertion) · **Flag:** `DIRECT_PUBLISH`. The worker runs only jobs that the API created, and the API creates them only behind the flag (PUB-07), so no flag check is added in the worker.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/MavenCentralPublisher.java` (`@Component implements RegistryPublisher`, the SPI from PUB-04)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/MavenCentralProperties.java` (`@ConfigurationProperties("emitkit.publish.maven-central")`: `baseUrl` default `https://central.sonatype.com`; `repoUrl` default `https://repo1.maven.org/maven2`; `pollTimeout` default `4m`)
- Create: `backend/worker-app/src/main/resources/publish/maven-central/publish.sh` (runs inside the sandbox)
- Create: `backend/worker-app/src/main/resources/publish/maven-central/publish-init.gradle.kts` (Gradle init script)
- Create: `backend/worker-app/src/test/resources/publish/maven-central/fixture-java/` and `fixture-kotlin/` (each a minimal Gradle project: settings, build file, one source file)
- Create: `backend/worker-app/src/test/java/dev/emitkit/worker/publish/MavenCentralPublisherTest.java`, `MavenCentralPublisherIT.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/PublishTarget.java` (PUB-04's record; add `Map<String,String> credentialMetadata`, see Interfaces)

## Interfaces

- **Consumes:**
  - From [PUB-01](PUB-01-publish-schema-credentials.md): `PublishSecrets(String token, String gpgPrivateKey, String gpgPassphrase)`. For `MAVEN_CENTRAL`, `token` is the Central Portal user token already encoded as `base64(username:password)`, sent as `Authorization: Bearer <token>`. Credential metadata keys: `namespace`, `gpgKeyId` (required by PUB-01).
  - From [PUB-03](PUB-03-publish-sandbox.md): `PublishSandboxRunner.run(PublishSandboxRequest, CancellationToken)`. The credentials tar is unpacked to `/run/publish` (tmpfs, `noexec`, so the script is run with `sh`, which does not need exec permission), then the command runs in `/work`, where the package files from `inputTar` are unpacked. Output is captured and redacted. The proxy allows only `CONNECT` to port 443; see Concerns.
  - From [PUB-04](PUB-04-publish-worker-npm.md): `RegistryPublisher` (`registry()`, `credentialFiles(PublishSecrets, PublishTarget)`, `command(PublishTarget)`, `classify(int exitCode, String output)`), `PublishOutcome(Status, registryUrl)` with `SUCCEEDED | FAILED | SKIPPED`, `PublishTarget(jobId, orgId, repoFullName, tag, version, packageDir)`, and the permanent-failure exception the runner maps to `FAILED` without a retry.
  - From PUB-04, one change this ticket needs: `PublishTarget` gains a seventh component `Map<String, String> credentialMetadata` (the credential's `metadata` JSON), set by `PublishJobRunner`. Without it the publisher cannot read `namespace`, `gpgKeyId`, `licenseName`, `licenseUrl` or `developerName`.
  - Existing: `dev.emitkit.common.messaging`, the generated Java SDK (`generators/java-sdk/src/main/resources/templates/java-sdk/build.gradle.kts.mustache`): a `java-library` and `maven-publish` project with a publication named `maven`, and the `rootProject.name` set to the artifact id in `settings.gradle.kts`.
- **Produces:**
  - `MavenCentralPublisher` bean with `registry() == PublishRegistry.MAVEN_CENTRAL`. PUB-04's dispatch picks it for `MAVEN_CENTRAL` jobs. It also serves Kotlin jobs (`PublishGenerator.KOTLIN` maps to `MAVEN_CENTRAL`).
  - `credentialFiles(secrets, target)` returns these files, written to `/run/publish`:
    - `token-header`: the single line `Authorization: Bearer <token>`.
    - `gpg-private-key.asc`: the armored key.
    - `gpg-passphrase`: the passphrase, no newline.
    - `publish.env`: `export` lines for `NAMESPACE`, `GPG_KEY_ID`, `VERSION`, `CENTRAL_BASE_URL`, `REPO_BASE_URL`, `POM_LICENSE_NAME`, `POM_LICENSE_URL`, `POM_DEVELOPER`, `POM_URL` (`https://github.com/{repoFullName}`). Values are single-quoted, with `'` written as `'\''`.
    - `publish.sh` and `publish-init.gradle.kts`: copied from the classpath resources.
    - Missing metadata (`namespace`, `gpgKeyId`, `licenseName`, `licenseUrl`, `developerName`): the permanent-failure exception with the message `Maven credential metadata is missing <keys>`, before the sandbox runs.
  - `command(target)` returns `sh /run/publish/publish.sh`.
  - `classify(exitCode, output)`: exit 0 and the last line `EMITKIT_RESULT PUBLISHED <url>` → `SUCCEEDED` with that url; exit 0 and `EMITKIT_RESULT SKIPPED <url>` → `SKIPPED`; anything else → `FAILED`. Output is already redacted.
  - Script contract (`publish.sh`):
    - Reads `$PUBLISH_DIR/publish.env` (default `PUBLISH_DIR=/run/publish`), and `WORK_DIR` (default `/work`) for the project.
    - Runs `gradle --no-daemon --init-script $PUBLISH_DIR/publish-init.gradle.kts publishMavenPublicationToBundleRepository`, with `BUNDLE_DIR` exported. The bundle is `$BUNDLE_DIR/{groupPath}/{artifactId}/{version}/`. `groupId`, `artifactId` and the version are read from that path, and the path's version must equal `VERSION`.
    - Namespace check: `groupId` equals `NAMESPACE` or starts with `NAMESPACE.`. Else stderr `EMITKIT_ERROR groupId is outside the verified namespace`, exit 1.
    - Idempotency: `GET $REPO_BASE_URL/{groupPath}/{artifactId}/{version}/{artifactId}-{version}.pom`. HTTP 200 → `EMITKIT_RESULT SKIPPED <url>`, exit 0, no upload.
    - Signs each artifact file (not `.asc` or checksums) with `gpg --batch --yes --pinentry-mode loopback --passphrase-file … --local-user $GPG_KEY_ID --armor --detach-sign`. Writes `.md5`, `.sha1`, `.sha256`, `.sha512` (first field only) for each file and each `.asc`.
    - Zips the bundle root to `$WORK_DIR/bundle.zip`. Uploads with `curl -sS -w '\n%{http_code}' -H @$PUBLISH_DIR/token-header -F bundle=@… "$CENTRAL_BASE_URL/api/v1/publisher/upload?publishingType=AUTOMATIC&name=$ARTIFACT_ID-$VERSION"`. The first line of the body is the deployment id. HTTP 400 or 409 whose body contains `already exists` or `already been published` (case-insensitive) → `EMITKIT_RESULT SKIPPED <url>`. Other non-2xx → stderr `EMITKIT_ERROR upload returned <code>`, exit 1.
    - Polls `POST $CENTRAL_BASE_URL/api/v1/publisher/status?id=<deployment id>` every 10 s, for at most `POLL_TIMEOUT` seconds (default 240). `deploymentState` `PUBLISHED` → `EMITKIT_RESULT PUBLISHED <url>`. `FAILED` → stderr `EMITKIT_ERROR deployment failed: <errors>`, exit 1. Still running at the budget → stderr `EMITKIT_ERROR not published within <n> s; check deployment <id>`, exit 1.
    - `<url>` = `https://central.sonatype.com/artifact/{groupId}/{artifactId}/{version}`.
    - A `trap` on EXIT removes `$GNUPGHOME`, `$BUNDLE_DIR`, `$WORK_DIR/bundle.zip`, and the three credential files. The script never runs with `set -x` and never echoes a credential file.
  - Init script (`publish-init.gradle.kts`): for every project, applies `maven-publish`; for a `java` plugin, `withSourcesJar()` and `withJavadocJar()`; sets `group` and `version` from the env, the `maven` publication's `artifactId` (the root project name), creating `maven` from `components["java"]` when the build has none; sets the POM `name` (artifact id), `url` and `scm.url` from `POM_URL`, `licenses` from `POM_LICENSE_NAME` and `POM_LICENSE_URL`, `developers` from `POM_DEVELOPER`; adds the repository `bundle` at `BUNDLE_DIR`.

## Tasks

### Task 1: Credential files, command and classify (pure Java)

- [ ] **Step 1: Write the failing test**

```java
// MavenCentralPublisherTest (unit, no sandbox)
@Test void credentialFiles_containExpectedNamesAndNoPlaintextInPublishEnv() { }   // publish.env has no key block or passphrase
@Test void credentialFiles_passphraseHasNoTrailingNewline() { }
@Test void missingLicenseName_failsBeforeSandbox() { }                              // permanent-failure exception, message names licenseName
@Test void missingNamespace_failsBeforeSandbox() { }
@Test void command_runsScriptFromTmpfsWithSh() { assertThat(cmd).isEqualTo("sh /run/publish/publish.sh"); }
@Test void classify_publishedLine_succeeded() { }                                    // exit 0 + "EMITKIT_RESULT PUBLISHED https://…/1.2.0"
@Test void classify_skippedLine_skipped() { }
@Test void classify_nonZeroExit_failed() { }
@Test void classify_zeroExitWithoutResultLine_failed() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherTest*'`

- [ ] **Step 3: Implement** `MavenCentralPublisher` and `MavenCentralProperties` as in **Produces**. Add `credentialMetadata` to `PublishTarget` and to `PublishJobRunner`'s construction (a one-line change in PUB-04's class). Shell-quote values in `publish.env` with a single helper method, and cover it in the first test.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherTest*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): maven central publisher SPI"`

### Task 2: The sandbox script and the init script

- [ ] **Step 1: Write the failing test**

```java
// MavenCentralPublisherIT: materialise the credential files with credentialFiles(...) into a temp PUBLISH_DIR,
// copy fixture-java into a temp WORK_DIR, run `sh publish.sh` on the host with PUBLISH_DIR and WORK_DIR set.
// Skipped with Assumptions when gradle, gpg, zip or curl is not on PATH.
// WireMock stands in for the Central Portal (CENTRAL_BASE_URL) and repo1 (REPO_BASE_URL).
@Test void publish_uploadsBundleWithSignaturesAndChecksums() {
  // repo GET -> 404; upload POST -> 201 body "dep-1"; status POST ?id=dep-1 -> {"deploymentState":"PUBLISHED"}
  // Expect: the multipart body holds .jar, -sources.jar, -javadoc.jar and .pom, each with .asc and four checksum files
  //         last stdout line: EMITKIT_RESULT PUBLISHED https://central.sonatype.com/artifact/com.acme.billing/billing-sdk/1.2.0
  //         the credential files are gone from PUBLISH_DIR afterwards
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherIT*'`

- [ ] **Step 3: Implement** `publish.sh` and `publish-init.gradle.kts` as in **Produces**. Build the repo and the fixture once, then reuse the fixture in Task 3. The script's `gradle` call uses the init script from `$PUBLISH_DIR`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherIT*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): maven central publish script and init script"`

### Task 3: Idempotency, namespace and failures

- [ ] **Step 1: Write the failing test**

```java
@Test void pomAlreadyOnRepo_skippedWithoutUpload() { }          // repo GET -> 200; no upload in the journal
@Test void uploadSaysAlreadyExists_skipped() { }                // upload -> 400 body "Deployment already exists"
@Test void groupOutsideNamespace_failsBeforeUpload() { }        // NAMESPACE=com.acme, fixture group org.other -> EMITKIT_ERROR line, no upload
@Test void groupUnderNamespace_passes() { }                     // NAMESPACE=com.acme, group com.acme.billing -> upload happens
@Test void deploymentFailed_nonZeroExitWithPortalErrors() { }   // status -> {"deploymentState":"FAILED","errors":{"validation":"missing url"}}
@Test void pollBudgetExhausted_failsWithDeploymentId() { }      // POLL_TIMEOUT=1, status -> VALIDATING
@Test void gpgKeyAndPassphrase_neverInOutputOrLogs() { }        // scan stdout, stderr and the Java log (Logback ListAppender)
                                                                // for "BEGIN PGP PRIVATE KEY BLOCK", the passphrase and the token
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherIT*'`

- [ ] **Step 3: Implement** the branches in `publish.sh`. For the log scan, run the classify-and-log path the way `PublishJobRunner` does: pass the redacted output through `RunLogger` and assert nothing secret reached it. Secret values are registered with `RunLogger.mask(...)` by PUB-04 before the run; the test checks that the mask worked.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentral*'`

- [ ] **Step 5: Commit**: `git commit -m "test(worker): maven publish idempotency, namespace and log capture"`

### Task 4: Java and Kotlin fixtures

- [ ] **Step 1: Write the failing test**

```java
@Test void kotlinProject_withoutMavenPublication_isPublished() { }   // fixture-kotlin: kotlin("jvm"), no publishing block
@Test void javaProject_withMavenPublication_keepsGeneratorArtifactId() { }   // fixture-java: maven-publish with publication "maven"
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherIT*'`

- [ ] **Step 3: Implement** the two fixtures (three files each, with Gradle wrapper omitted; the test uses the host `gradle`) and make the init script pass both.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherIT*'`

- [ ] **Step 5: Commit**: `git commit -m "test(worker): maven publish fixtures for java and kotlin"`

---

## Concerns (for the PR description)

- **PUB-04 changes this ticket needs:** `PublishTarget.credentialMetadata`, set by `PublishJobRunner`. Without it, Task 1 cannot run.
- **License and developer metadata:** the Central Portal requires a license and a developer in the POM. PUB-01 does not require these keys, and PUB-08 must enter `licenseName`, `licenseUrl` and `developerName` for Maven credentials. This ticket fails with a clear message when they are missing.
- **Proxy port:** PUB-03's proxy allows only `CONNECT` to port 443. The e2e registry mocks serve plain HTTP, so E2E-01 needs a decision on that (see E2E-01 Concerns). This ticket's IT runs without the proxy.
- **Poll budget:** the script polls for 4 minutes to fit PUB-03's 5-minute sandbox timeout. A slower Portal deployment fails the job with the deployment id in the message, and a re-publish retries it.
- **Toolchain:** the sandbox image needs `gradle`, `gpg`, `zip`, `curl`, `md5sum`, `sha1sum`, `sha256sum`, `sha512sum`. If `emitkit/toolchain` lacks any of them, add them in GEN-19's Dockerfile and say so in the PR.

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on (enforced at enqueue by PUB-07).
- [ ] PR description lists what this ticket **Produces** (the SPI implementation, the `publish.env` keys, the `EMITKIT_RESULT` contract) so E2E-01 can start, and the concerns above.
