# PUB-06 · Maven Central publisher (Java + Kotlin)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Publish a generated Java or Kotlin SDK to Maven Central through the Central Portal. The build, GPG signing, bundle and upload all run inside the publish sandbox, with the signing key and token kept on tmpfs.

**Lane:** WRK · **Depends on:** [PUB-04](PUB-04-publish-worker-npm.md) · **Size budget:** ~650 changed lines (hard limit 1000) · **Branch:** `ticket/pub-06`

**Spec:** v2 §6.4 (Credentials, Execution, Idempotency), §11 (Maven Central mocked with WireMock; log-capture assertion) · **Flag:** `DIRECT_PUBLISH`. The worker runs only jobs that the API created, and the API creates them only behind the flag (PUB-07), so no flag check is added in the worker.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/MavenCentralPublisher.java` (`@Component implements RegistryPublisher`, the SPI from PUB-04)
- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/publish/MavenCentralProperties.java` (`@ConfigurationProperties("emitkit.publish.registries.maven-central")`: `url` default `https://central.sonatype.com`; `repoUrl` default `https://repo1.maven.org/maven2`; `totalBudget` default `270s`, which must stay under PUB-03's 5 m sandbox timeout. PUB-03's Squid allowlist and the e2e overlay read the same two URLs. If PUB-04 already provides a shared registries properties class, add `repoUrl` and `totalBudget` there instead of a second class)
- Create: `backend/worker-app/src/main/resources/publish/maven-central/publish.sh` (runs inside the sandbox)
- Create: `backend/worker-app/src/main/resources/publish/maven-central/publish-init.gradle.kts` (Gradle init script)
- Create: `backend/worker-app/src/test/resources/publish/maven-central/fixture-java/` and `fixture-kotlin/` (each a minimal Gradle project: settings, build file, one source file)
- Create: `backend/worker-app/src/test/java/dev/emitkit/worker/publish/MavenCentralPublisherTest.java`, `MavenCentralPublisherIT.java`

## Interfaces

- **Consumes:**
  - From [PUB-01](PUB-01-publish-schema-credentials.md): `PublishSecrets(String token, String gpgPrivateKey, String gpgPassphrase)`. For `MAVEN_CENTRAL`, `token` is the Central Portal user token already encoded as `base64(username:password)`, sent as `Authorization: Bearer <token>`. Credential metadata keys: `namespace`, `gpgKeyId` (required by PUB-01).
  - From [PUB-03](PUB-03-publish-sandbox.md): `PublishSandboxRunner.run(PublishSandboxRequest, CancellationToken)`. The credentials tar is unpacked to `/run/publish` (tmpfs, `noexec`, so the script is run with `sh`, which does not need exec permission), then the command runs in `/work`, where the package files from `inputTar` are unpacked. Output is captured and redacted. The proxy allows `CONNECT` to port 443 on allowlisted hosts only (the e2e overlay also allows plain HTTP to the mock hosts); see Concerns. The sandbox sets `HTTPS_PROXY` and `HTTP_PROXY`. `curl` honours them; Gradle does not, so the script passes JVM proxy properties.
  - From [PUB-04](PUB-04-publish-worker-npm.md): `RegistryPublisher` (`registry()`, `credentialFiles(PublishSecrets, PublishTarget)`, `command(PublishTarget)`, `classify(int exitCode, String output)`), `PublishOutcome(Status, registryUrl)` with `SUCCEEDED | FAILED | SKIPPED`, `PublishTarget(jobId, orgId, repoFullName, tag, version, packageDir, credentialMetadata)`, and the permanent-failure exception the runner maps to `FAILED` without a retry.
  - From PUB-04: `PublishTarget`'s seventh component `Map<String, String> credentialMetadata` (the credential's `metadata` JSON, set by `PublishJobRunner`), and its permanent-failure exception (named `PermanentPublishException` below; use PUB-04's real name). The publisher reads `namespace`, `gpgKeyId`, `licenseName`, `licenseUrl` and `developerName` from it. Registry URLs come from `emitkit.publish.registries.maven-central.*`, not from constants.
  - Existing: `dev.emitkit.common.messaging`, the generated Java SDK (`generators/java-sdk/src/main/resources/templates/java-sdk/build.gradle.kts.mustache`): a `java-library` and `maven-publish` project with a publication named `maven`, and the `rootProject.name` set to the artifact id in `settings.gradle.kts`.
- **Produces:**
  - `MavenCentralPublisher` bean with `registry() == PublishRegistry.MAVEN_CENTRAL`. PUB-04's dispatch picks it for `MAVEN_CENTRAL` jobs. It also serves Kotlin jobs (`PublishGenerator.KOTLIN` maps to `MAVEN_CENTRAL`).
  - `credentialFiles(secrets, target)` returns these files, written to `/run/publish`:
    - `token-header`: the single line `Authorization: Bearer <token>`. `token` must be valid base64 that decodes to `username:password` (the Central Portal's "Generate User Token" pair); otherwise `PermanentPublishException` with the message `Maven token is not base64(username:password)`, which never contains the token.
    - `gpg-private-key.asc`: the armored key.
    - `gpg-passphrase`: the passphrase, no newline.
    - `publish.env`: `export` lines for `NAMESPACE`, `GPG_KEY_ID`, `VERSION`, `CENTRAL_BASE_URL`, `REPO_BASE_URL`, `TOTAL_BUDGET` (seconds), `POM_LICENSE_NAME`, `POM_LICENSE_URL`, `POM_DEVELOPER`, `POM_URL` (`https://github.com/{repoFullName}`). Values are single-quoted, with `'` written as `'\''`.
    - `publish.sh` and `publish-init.gradle.kts`: copied from the classpath resources.
    - Missing metadata (`namespace`, `gpgKeyId`, `licenseName`, `licenseUrl`, `developerName`): `PermanentPublishException` with the message `Maven credential metadata is missing <keys>`, before the sandbox runs.
  - `command(target)` returns `sh /run/publish/publish.sh`.
  - `classify(exitCode, output)`: exit 0 and the last line `EMITKIT_RESULT PUBLISHED <url>` → `SUCCEEDED` with that url; exit 0 and `EMITKIT_RESULT SKIPPED <url>` → `SKIPPED`; anything else → `FAILED`. Output is already redacted.
  - Script contract (`publish.sh`, POSIX `sh`):
    - Reads `$PUBLISH_DIR/publish.env` (default `PUBLISH_DIR=/run/publish`) and uses `WORK_DIR` (default `/work`) for the project. Records `START=$(date +%s)`.
    - `GNUPGHOME=$PUBLISH_DIR/gnupg` (tmpfs, mode 0700), `GRADLE_USER_HOME=$WORK_DIR/.gradle`, `BUNDLE_DIR=$WORK_DIR/bundle` (the root filesystem is read-only, so every writable path is on a tmpfs). The key never touches another path.
    - Imports the key: `gpg --batch --pinentry-mode loopback --passphrase-file $PUBLISH_DIR/gpg-passphrase --import $PUBLISH_DIR/gpg-private-key.asc`, then checks that `gpg --list-secret-keys --with-colons "$GPG_KEY_ID"` finds it. Not found: stderr `EMITKIT_ERROR GPG key id <id> is not in the imported key`, exit 1, before the build.
    - Builds with `gradle --no-daemon --init-script $PUBLISH_DIR/publish-init.gradle.kts -Dhttp.proxyHost=… -Dhttp.proxyPort=… -Dhttps.proxyHost=… -Dhttps.proxyPort=… publishMavenPublicationToBundleRepository`, where host and port are parsed from `HTTPS_PROXY` and `HTTP_PROXY` (skipped when unset, as in the host IT). The bundle is `$BUNDLE_DIR/{groupPath}/{artifactId}/{version}/`. `groupId`, `artifactId` and the version are read from that path, and the path's version must equal `VERSION`.
    - Namespace check: `groupId` equals `NAMESPACE` or starts with `NAMESPACE.`. Else stderr `EMITKIT_ERROR groupId is outside the verified namespace`, exit 1.
    - Idempotency: `curl -sS -o /dev/null -w '%{http_code}' $REPO_BASE_URL/{groupPath}/{artifactId}/{version}/{artifactId}-{version}.pom`. HTTP 200 → `EMITKIT_RESULT SKIPPED <url>`, exit 0, no upload. Central's CDN lags a fresh publish by minutes, so this catches only older versions; the next two rules catch the rest.
    - Signs each artifact file (not `.asc` or checksums) with `gpg --batch --yes --pinentry-mode loopback --passphrase-file … --local-user $GPG_KEY_ID --armor --detach-sign`. Writes `.md5`, `.sha1`, `.sha256`, `.sha512` (first field only) for each file and each `.asc`.
    - Zips the bundle root to `$WORK_DIR/bundle.zip` with `jar --create --no-manifest --file $WORK_DIR/bundle.zip -C $BUNDLE_DIR .` (the JDK's tool; the image need not have `zip`). Uploads with `curl -sS -w '\n%{http_code}' -H @$PUBLISH_DIR/token-header -F bundle=@… "$CENTRAL_BASE_URL/api/v1/publisher/upload?publishingType=AUTOMATIC&name=$ARTIFACT_ID-$VERSION"`. Success is 201 with the deployment id as the whole body. HTTP 400 or 409 whose body matches `already (exists|been published|published)` (case-insensitive) → `EMITKIT_RESULT SKIPPED <url>`. Other non-2xx: stderr `EMITKIT_ERROR upload returned <code>`, exit 1 (the body is not printed).
    - Polls `POST $CENTRAL_BASE_URL/api/v1/publisher/status?id=<deployment id>` (same `-H @token-header`) every 10 s while `now - START < TOTAL_BUDGET`. `deploymentState` `PUBLISHED` → `EMITKIT_RESULT PUBLISHED <url>`. `FAILED` whose `errors` match the same `already …` pattern → `SKIPPED` (the Portal can report a duplicate as a failed deployment). Any other `FAILED`: stderr `EMITKIT_ERROR deployment failed: <errors>`, exit 1. Still running at the budget: stderr `EMITKIT_ERROR not published within <n> s; check deployment <id>`, exit 1. A later re-publish of that version uploads again, the Portal answers "already", and the job ends `SKIPPED`.
    - `<url>` = `https://central.sonatype.com/artifact/{groupId}/{artifactId}/{version}`.
    - A `trap` on EXIT removes `$GNUPGHOME` (after `gpgconf --kill gpg-agent`), `$BUNDLE_DIR`, `$WORK_DIR/bundle.zip`, and the three credential files. The script never runs with `set -x`, never echoes a credential file, and never prints the upload response body.
  - Init script (`publish-init.gradle.kts`): for every project, applies `maven-publish`; for a `java` plugin, `withSourcesJar()` and `withJavadocJar()`; sets `group` and `version` from the env, the `maven` publication's `artifactId` (the root project name), creating `maven` from `components["java"]` when the build has none (the Kotlin SDK has no publishing block, and its javadoc jar is empty, which Central accepts); sets the POM `name` (artifact id), `url` and `scm.url` from `POM_URL`, `licenses` from `POM_LICENSE_NAME` and `POM_LICENSE_URL`, `developers` from `POM_DEVELOPER`; adds the repository `bundle` at `BUNDLE_DIR`. Dependency and plugin resolution go through the allowlisted host only: after each project evaluates, its `repositories` are cleared and replaced by one Maven repository at `REPO_BASE_URL`, and `settings.pluginManagement.repositories` is replaced the same way. The generated builds use `mavenCentral()`, whose host `repo.maven.apache.org` is not in the Squid allowlist, and Kotlin plugins would otherwise come from `plugins.gradle.org`.

## Tasks

### Task 1: Credential files, command and classify (pure Java)

- [ ] **Step 1: Write the failing test**

```java
// MavenCentralPublisherTest (unit, no sandbox)
@Test void credentialFiles_containExpectedNamesAndNoPlaintextInPublishEnv() { }   // publish.env has no key block or passphrase
@Test void credentialFiles_passphraseHasNoTrailingNewline() { }
@Test void missingLicenseName_failsBeforeSandbox() { }                              // permanent-failure exception, message names licenseName
@Test void missingNamespace_failsBeforeSandbox() { }
@Test void tokenNotBase64UserColonPassword_failsBeforeSandbox() { }                 // message has no token text
@Test void registryUrls_comeFromProperties_notConstants() { }                       // url and repoUrl overridden to http://mock:8080 appear in publish.env
@Test void command_runsScriptFromTmpfsWithSh() { assertThat(cmd).isEqualTo("sh /run/publish/publish.sh"); }
@Test void classify_publishedLine_succeeded() { }                                    // exit 0 + "EMITKIT_RESULT PUBLISHED https://…/1.2.0"
@Test void classify_skippedLine_skipped() { }
@Test void classify_nonZeroExit_failed() { }
@Test void classify_zeroExitWithoutResultLine_failed() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherTest*'`

- [ ] **Step 3: Implement** `MavenCentralPublisher` and `MavenCentralProperties` as in **Produces**. Shell-quote values in `publish.env` with a single helper method, and cover it in the first test.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*MavenCentralPublisherTest*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): maven central publisher SPI"`

### Task 2: The sandbox script and the init script

- [ ] **Step 1: Write the failing test**

```java
// MavenCentralPublisherIT: materialise the credential files with credentialFiles(...) into a temp PUBLISH_DIR,
// copy fixture-java into a temp WORK_DIR, run `sh publish.sh` on the host with PUBLISH_DIR and WORK_DIR set.
// Skipped with Assumptions when gradle, gpg, jar or curl is not on PATH, but never when the env var CI is set (then a missing tool fails the test).
// The test generates a throwaway RSA key with `gpg --batch --passphrase <p> --quick-generate-key` in its own GNUPGHOME and exports it with --export-secret-keys --armor.
// WireMock stands in for the Central Portal (CENTRAL_BASE_URL) and repo1 (REPO_BASE_URL).
@Test void publish_uploadsBundleWithSignaturesAndChecksums() {
  // repo GET -> 404; upload POST -> 201 body "dep-1"; status POST ?id=dep-1 -> {"deploymentState":"PUBLISHED"}
  // Expect: the multipart body holds .jar, -sources.jar, -javadoc.jar and .pom, each with .asc and four checksum files
  //         last stdout line: EMITKIT_RESULT PUBLISHED https://central.sonatype.com/artifact/com.acme.billing/billing-sdk/1.2.0
  //         the credential files, the gnupg directory and bundle.zip are gone afterwards; the key was imported only under $PUBLISH_DIR/gnupg
  //         the upload request carried `Authorization: Bearer <token>` and the journal shows the status poll used the same header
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
@Test void deploymentFailedAsDuplicate_skipped() { }            // status -> FAILED, errors "Component ... has already been published"
@Test void gpgKeyIdNotInImportedKey_failsBeforeBuild() { }
@Test void pollBudgetExhausted_failsWithDeploymentId() { }      // TOTAL_BUDGET=1, status -> VALIDATING; message names dep-1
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
@Test void kotlinProject_withoutMavenPublication_isPublished() { }   // fixture-kotlin: kotlin("jvm"), no publishing block. Needs the Kotlin plugin from a real repository,
                                                                       // so it runs only with -Dpublish.it.network=true (a nightly job) and is skipped otherwise.
@Test void initScript_replacesRepositoriesWithRepoBaseUrl() { }      // java fixture declares mavenCentral(); the build resolves nothing from it (offline, no dependencies)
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
- **Proxy and e2e:** the registry URLs are configurable (`emitkit.publish.registries.maven-central.url` and `.repo-url`). E2E-01 points them at its mocks and uses the e2e Squid overlay that allows plain HTTP to those hosts only (no test CA). This ticket's IT runs without the proxy.
- **Time budget:** the whole script (build, sign, upload, poll) is limited to `totalBudget` (270 s) to fit PUB-03's 5-minute sandbox timeout. A slower deployment fails the job with the deployment id in the message. A re-publish uploads again, the Portal answers "already", and the job ends `SKIPPED`.
- **Image:** the sandbox runs PUB-03's `emitkit/publisher:1` image (built from `deploy/docker/publisher/`), not `emitkit/toolchain`, which has no network tools, gradle or gpg. This script needs from it: `gradle` with JDK 21 (the `jar` tool zips the bundle, so no `zip` binary is needed), `gpg`, `curl`, `sh`, and coreutils checksums (`md5sum`, `sha1sum`, `sha256sum`, `sha512sum`). If `curl` is missing from the image, report it against PUB-03.

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-06`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on (enforced at enqueue by PUB-07).
- [ ] PR description lists what this ticket **Produces** (the SPI implementation, the `publish.env` keys, the `EMITKIT_RESULT` contract) so E2E-01 can start, and the concerns above.
