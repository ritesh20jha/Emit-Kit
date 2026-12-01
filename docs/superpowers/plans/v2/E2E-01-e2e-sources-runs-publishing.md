# E2E-01 · E2E: sources, schedules, previews, publishing

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove the v2 run and publishing features end to end on the parity stack: a URL spec source, scheduled runs, PR previews, publishing to Verdaccio, pypiserver and a Maven Central mock through the egress proxy, and the v2 outputs in the run files.

**Lane:** WEB · **Depends on:** [SRC-09](SRC-09-web-sources-settings.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [SCH-02](SCH-02-scheduler.md), [SCH-03](SCH-03-web-schedule-panel.md), [PRV-02](PRV-02-pr-preview-pipeline.md), [PRV-03](PRV-03-web-pr-previews.md), [PUB-05](PUB-05-publish-pypi.md), [PUB-06](PUB-06-publish-maven-central.md), [PUB-09](PUB-09-web-versions-publish.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md), [GEN-31](GEN-31-template-overrides-pipeline.md), [GEN-33](GEN-33-template-overrides-list.md), [CFG-02](CFG-02-web-config-v2.md), [GEN-22](GEN-22-postman-generator.md), [GEN-23](GEN-23-mock-server-generator.md), [GEN-24](GEN-24-react-query-generator.md), [GEN-25](GEN-25-docs-site-generator.md) · **Size budget:** ~850 changed lines (hard limit 1000; keep JSON mappings compact) · **Branch:** `ticket/e2e-01`

**Spec:** v2 §1 exit criteria 2 and 3 (every feature has end-to-end coverage; the v1 Playwright suite and parity checklist still pass with all v2 flags on) · **Flag:** every v2 flag on (the stack enables them; see Task 2)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Review focus 2 applies to the URL source: the SSRF guard stays on for every host except the test allowlist, which exists only under the `e2e` Spring profile (Task 1).

---

## Files

- Create: `frontend/e2e/parity/v2/support/registries.ts` (reads of Verdaccio, pypiserver and the Maven mock; `serveTaggedPackage`; `startRunForSource`; `scheduleDueNow`)
- Create: `frontend/e2e/parity/v2/sources.spec.ts`, `schedules.spec.ts`, `previews.spec.ts`, `publishing.spec.ts`, `outputs.spec.ts`
- Create: `deploy/compose/e2e/spec-mock/mappings/billing-v2.json` (the URL spec, served by WireMock)
- Create: `deploy/compose/e2e/wiremock/mappings/pulls.json` (only the GitHub routes the previews need that `git-data.json` lacks)
- Create: `deploy/sandbox/publish-egress/docker-compose.e2e.yml` (overlay on PUB-03's compose: the three registry mocks and the e2e Squid config; runs on the sandbox daemon)
- Create: `deploy/sandbox/publish-egress/e2e/squid.e2e.conf`, `e2e/verdaccio/config.yaml`, `e2e/maven-mock/mappings/central.json`
- Modify: `deploy/compose/docker-compose.e2e.yml` (profile, registry URLs and the spec test host for `api` and `worker`; service `spec-mock`)
- Modify: `deploy/compose/e2e.sh` (start and stop the publish overlay when `E2E_SANDBOX_SOCKET` is set; enable every v2 flag, see Task 2)
- Modify: `frontend/e2e/parity/support/db.ts` (add `execSql`; if E2E-02 added it first, reuse it)
- Create: `backend/common/src/main/java/dev/emitkit/common/http/SpecFetchTestHosts.java`
- Modify: `backend/common/src/main/java/dev/emitkit/common/http/SafeHttpFetcher.java` (a `create(boolean allowHttp, Set<String> testAllowedHosts)` overload)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/config/SpecFetchTestHostsConfig.java` (binds the property and enforces the profile rule for the API)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/config/SpecFetchConfig.java` (SRC-07's `SafeHttpFetcher` bean: bind the property, enforce the profile rule, call the new `create` overload) and SRC-02's URL validation in `backend/api-app/src/main/java/dev/emitkit/api/projects/SpecSourceService.java` (use the real class name SRC-02 created), which accepts `http` only under the `dev` profile today
- Test: `backend/common/src/test/java/dev/emitkit/common/http/SafeHttpFetcherTest.java` (two tests added), `backend/common/src/test/java/dev/emitkit/common/http/SpecFetchTestHostsTest.java`

`frontend/playwright.config.ts` needs no change: the `parity` project already matches `parity/**/*.spec.ts` (so `parity/v2/` is picked up), and `E2E_PARITY=1` runs one file at a time with a 60 s test timeout. Long tests set their own `test.setTimeout` (a run takes about 2.5 minutes).

## Interfaces

- **Consumes:**
  - The v2 tickets in **Depends on** and what they pull in: SRC-02 (the spec-source API), SRC-03 (`specSourceId` in the start-run body), SCH-01, PRV-01, PUB-01..04, PUB-07, FLAG-01 (table `feature_flags(key, enabled, org_allowlist)`; 30 s cache), CFG-01.
  - Existing helpers in `frontend/e2e/parity/support/`: `login`, `acmeOrgId`, `openSharedProject`, `createExistingProject`, `removeProjectFor`, `saveConfig`, `startRun`, `manifestOf`, `runFacts`, `xsrfHeaders` (api.ts); `requests` / `onlyRequest` / `bodyOf` / `resetJournal` (mockJournal.ts); `addMapping` / `removeMapping` / `sweepTempStubs` (mockStubs.ts); `requirePipeline`, `listRuns`, `waitForRun`, `webhookSecret`, `deliver` (pipeline.ts); `deliverPullRequest`, `mergedPullRequestEvent` (pullRequestEvent.ts); `queryRows` / `ulid` / `sqlString` (db.ts); `blobSha`, `addSpecStub` (specFixtures.ts).
  - Output paths follow SRC-04's `OutputLayout`: the default source writes under the config's output dir (`.emitkit/`, as v1); another source writes under `.emitkit/{slug}/`.
  - PUB-03's publish egress compose (`deploy/sandbox/publish-egress/docker-compose.yml`, service `proxy`, container `emitkit-publish-proxy`, networks `emitkit-publish` and `publish-egress`, config at `/etc/squid/squid.conf`, allowlist include `/etc/squid/allowlist.conf`).
  - PUB-04, PUB-05, PUB-06: registry URLs are configurable as `emitkit.publish.registries.npm.url`, `.pypi.url`, `.maven-central.url` and `.maven-central.repo-url` (env `EMITKIT_PUBLISH_REGISTRIES_NPM_URL` and so on).
  - The `VersionResponse` of PUB-07 (`id`, `specSourceId`, `publishes`) and the PUB-09 chips.
- **Produces:**
  - `frontend/e2e/parity/v2/support/registries.ts`:
    - `verdaccioToken(): Promise<string>`: `PUT http://127.0.0.1:4873/-/user/org.couchdb.user:e2e-publisher` with `{"name":"e2e-publisher","password":"e2e-publisher-pass"}`; returns `token`. A second call logs in (`409` → `POST` the same body to `/-/user/…`) so the helper is idempotent.
    - `npmVersions(name: string): Promise<string[]>`, `pypiFiles(name: string): Promise<string[]>` (links on the pypiserver `simple` page), `mavenUploads(): Promise<number>` (POSTs to `/api/v1/publisher/upload` in the maven-mock journal).
    - `startRunForSource(page, projectId, specSourceId, dryRun): Promise<string>`: `POST /api/v1/projects/{id}/runs` with `{dryRun, specSourceId}`.
    - `scheduleDueNow(sourceId: string): void`: `execSql` sets `next_fire_at = now() - interval '1 minute'` on `run_schedules` for the source. The clock is not moved; the row is made due.
    - `serveTaggedPackage(page, runId, repo, tag, prefix)`: the GitHub mock is stateless, so the publish worker finds no files at the tag. This reads the run's manifest and each file under `prefix` (`GET /api/v1/runs/{id}/files/{path}`), then adds temporary stubs (`addMapping`, removed by `sweepTempStubs`) for `GET /repos/{repo}/git/trees/{tag}` (recursive listing, blob shas from `blobSha`) and `GET /repos/{repo}/contents/{path}` with `ref={tag}` (base64 content), the two calls `VcsClient.listBlobShas` and `getFile` make.
  - Overlay services on the sandbox daemon (`publish-egress` network, container ports published on `127.0.0.1`): `verdaccio` (4873), `pypiserver` (8084 on the host, 8080 inside), `maven-mock` (WireMock, 8090 on the host, 8080 inside, admin under `/__admin`).
  - `spec-mock` (WireMock on the compose `app` network only, `http://spec-mock:8080`).
  - Test-only config: `emitkit.spec-fetch.test-allowed-hosts` (list, default empty). A host in it skips the blocked-address check and may use `http`; the DNS-pinned single-resolution connection still applies. A non-empty list under any profile set that lacks `e2e` stops the app at startup.

## Tasks

### Task 1: Test-only host allowlist, enforced by profile

- [ ] **Step 1: Write the failing test**

```java
// SafeHttpFetcherTest (two new tests; the existing SRC-06 tests stay unchanged)
@Test void allowedTestHost_privateAddress_fetchedOverHttp() {
  // allowedHosts = {"spec-mock"}, resolver "spec-mock" -> 172.20.0.5 (private), body served by WireMock
  // expect: 200 body returned; the request connected to 172.20.0.5 (the first resolved address)
}
@Test void otherHost_privateAddress_stillBlocked() { /* "internal.test" -> 10.0.0.5, not listed -> SPEC_FETCH_BLOCKED */ }
// SpecFetchTestHostsTest (plain unit test of SpecFetchTestHosts.of(hosts, activeProfiles))
@Test void emptyList_anyProfile_ok() { }
@Test void nonEmptyList_withE2eProfile_ok() { }
@Test void nonEmptyList_withProdProfileOnly_throwsIllegalState() { }   // message names the property, never a host value
@Test void nonEmptyList_withNoProfile_throwsIllegalState() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :common:test --tests '*SafeHttpFetcherTest*' --tests '*SpecFetchTestHostsTest*'`

- [ ] **Step 3: Implement**
  - `SpecFetchTestHosts` (common, plain Java): `static Set<String> of(List<String> hosts, Collection<String> activeProfiles)`. Returns the lower-cased set, or throws `IllegalStateException("emitkit.spec-fetch.test-allowed-hosts is only allowed under the e2e profile")` when the list is non-empty and `activeProfiles` lacks `e2e`.
  - `SafeHttpFetcher.create(boolean allowHttp, Set<String> testAllowedHosts)`: for a host in the set, skip the `BlockedAddresses` check on its resolved addresses and accept `http`. The resolve-once and connect-to-resolved-address behaviour is unchanged. `create(boolean)` calls it with `Set.of()`.
  - API: `SpecFetchTestHostsConfig` (a `@Configuration`) builds a `Set<String>` bean from `@Value("${emitkit.spec-fetch.test-allowed-hosts:}") List<String>` and `Environment.getActiveProfiles()` through `SpecFetchTestHosts.of`. A throwing bean method fails the context. Worker: `SpecFetchConfig` does the same and passes the set to `SafeHttpFetcher.create(allowHttp, set)`. The API's spec-source URL validation accepts `http` for a host in the set, besides the `dev` profile.
  - This is a deliberate exception to review focus 2. Say so in the PR description.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :common:test :api-app:test --tests '*SpecSource*' :worker-app:test --tests '*UrlSpecFetcher*'`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): e2e-profile-only host allowlist for the spec fetcher"`

### Task 2: Stack services, flags, profile and the registry helpers

- [ ] **Step 1: Write the failing test**

```ts
// frontend/e2e/parity/v2/sources.spec.ts (first test, written before the stack changes)
import { expect, test } from '@playwright/test';
import { mavenUploads, pypiFiles, verdaccioToken } from './support/registries';

test('the registry mocks answer on their host ports', async () => {
  expect(await verdaccioToken()).toMatch(/\S+/);            // Verdaccio up, user created
  expect(await pypiFiles('nothing-here')).toEqual([]);      // pypiserver up, empty index
  expect(await mavenUploads()).toBe(0);                     // maven-mock admin up
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts -g "registry mocks"`

- [ ] **Step 3: Implement**
  - `deploy/sandbox/publish-egress/docker-compose.e2e.yml` (used as `-f docker-compose.yml -f docker-compose.e2e.yml`, with the same project name as PUB-03's compose):
    - `verdaccio`: image `verdaccio/verdaccio` pinned to an exact 6.x tag, `networks: [publish-egress]`, `ports: ["127.0.0.1:4873:4873"]`, config `./e2e/verdaccio/config.yaml` (htpasswd auth, `$authenticated` may publish, no `proxy:` uplink, so nothing leaves).
    - `pypiserver`: image `pypiserver/pypiserver` pinned, command `run -P . -a . /data/packages`, `ports: ["127.0.0.1:8084:8080"]`, `networks: [publish-egress]`.
    - `maven-mock`: image `wiremock/wiremock:3.13.2`, `command: ["--port", "8080"]`, `ports: ["127.0.0.1:8090:8080"]`, mappings `./e2e/maven-mock/mappings`, `networks: [publish-egress]`.
    - `proxy`: mounts `./e2e/squid.e2e.conf` over `/etc/squid/squid.conf`. `squid.e2e.conf` is PUB-03's config plus `acl mock_hosts dstdomain verdaccio pypiserver maven-mock` and `http_access allow mock_hosts` before `http_access deny all`. It allows plain HTTP to those three hosts only. There is no test CA and no TLS interception; production `squid.conf` is untouched. Keep the two files' shared rules identical (note it in a comment).
  - `central.json` (maven-mock): `POST /api/v1/publisher/upload` → 201 body `dep-e2e-1`; `POST /api/v1/publisher/status` → `{"deploymentState":"PUBLISHED"}`; `GET /maven2/dev/emitkit/**` → 404, priority 1 (so the first publish is not skipped by the pre-check); `GET /maven2/**` at priority 10 proxies to `https://repo1.maven.org` (the generated Java SDK needs Jackson at build time). The maven spec therefore needs internet from the sandbox host and is gated by `E2E_PUBLISH_ONLINE=1`.
  - `deploy/compose/docker-compose.e2e.yml`:
    - `api` and `worker`: `SPRING_PROFILES_ACTIVE: prod,e2e` and `EMITKIT_SPEC_FETCH_TEST_ALLOWED_HOSTS: spec-mock`.
    - `worker`: `EMITKIT_PUBLISH_SANDBOX_IMAGE: ${E2E_PUBLISHER_IMAGE:-emitkit/publisher:test}` (PUB-03's publisher image, built from `deploy/docker/publisher/` and loaded on the sandbox daemon; document the build command in `e2e.sh`'s header next to the toolchain image), and `EMITKIT_PUBLISH_REGISTRIES_NPM_URL: http://verdaccio:4873`, `EMITKIT_PUBLISH_REGISTRIES_PYPI_URL: http://pypiserver:8080/`, `EMITKIT_PUBLISH_REGISTRIES_MAVEN_CENTRAL_URL: http://maven-mock:8080`, `EMITKIT_PUBLISH_REGISTRIES_MAVEN_CENTRAL_REPO_URL: http://maven-mock:8080/maven2`. These hosts resolve inside the publish sandbox through Squid, not on the app network.
    - `spec-mock`: WireMock, mappings `./e2e/spec-mock/mappings`, `networks: [app]` only (no egress), healthcheck like `github`.
  - `deploy/compose/e2e.sh`: in `up`, when `E2E_SANDBOX_SOCKET` is set, run `DOCKER_HOST=unix://$E2E_SANDBOX_SOCKET docker compose -p emitkit-e2e-publish -f ../sandbox/publish-egress/docker-compose.yml -f ../sandbox/publish-egress/docker-compose.e2e.yml up -d --wait`; `down` runs the matching `down -v`. Then enable the flags once, in a function `enable_v2_flags` (add it only if it is not already defined by E2E-02): `docker exec emitkit-e2e-postgres-1 sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "UPDATE feature_flags SET enabled = true"'`, then `sleep 31` (the flag cache lives 30 s). Comment: the v1 parity suite runs with every v2 flag on. The statement is idempotent.
  - `db.ts`: add `export function execSql(sql: string): void` only if absent. It uses `docker exec -i … psql … -v ON_ERROR_STOP=1` with the SQL on stdin and the same error handling as `queryRows` (the error never echoes the SQL). It is the only writing helper.
  - `support/registries.ts`: the helpers listed in **Produces**. Use `fetch` against `127.0.0.1`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `E2E_SANDBOX_SOCKET=<sandbox socket> bash deploy/compose/e2e.sh up` then `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts -g "registry mocks"`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): registry and spec mock services for v2 parity specs"`

### Task 3: Sources and PR previews

- [ ] **Step 1: Write the failing test**

```ts
// sources.spec.ts
test('a URL source is fetched and generates under its own folder', async ({ page, request }) => {
  // requirePipeline(); login; openSharedProject (acme/billing-api)
  // UI: Settings > Spec sources > Add source: name "billing-v2", kind URL, URL http://spec-mock:8080/billing-v2.yaml
  // startRunForSource(page, projectId, sourceId, false) -> waitForRun(..., 'SUCCESS')
  // manifestOf(...) paths start with ".emitkit/billing-v2/sdk/typescript/"
  // a default-source run still writes ".emitkit/sdk/typescript/" (v1 layout unchanged)
});
test('a URL pointing at the metadata address is refused', async ({ page }) => {
  // UI add source with https://169.254.169.254/latest/meta-data/ (creation passes; the address is checked at fetch time):
  // the run fails with failureCode SPEC_FETCH_BLOCKED, and the run page shows that code
});
// previews.spec.ts
test('PR preview: opening a PR creates one comment, then synchronize updates it', async ({ request }) => {
  // requirePipeline(); turn "PR previews" on through the PRV-03 toggle
  // addMapping GET /repos/acme/billing-api/pulls/7/files -> ["openapi/billing.yaml"]
  // deliverPullRequest(action "opened", head sha A) -> outcome status "queued"; the run has trigger PR_PREVIEW, dryRun true
  // journal: exactly one POST /repos/acme/billing-api/issues/7/comments whose body has "<!-- emitkit:preview -->"
  // deliverPullRequest(action "synchronize", head sha B) with a temp stub for GET comments that returns that comment
  //   (authored by the token's user login) -> journal: one PATCH .../issues/comments/{id}; still one POST;
  //   no POST /git/refs and no POST /pulls (a preview never tags or opens a PR)
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts e2e/parity/v2/previews.spec.ts`

- [ ] **Step 3: Implement** the specs. `pulls.json` adds only what `git-data.json` lacks (check it first): `GET /repos/acme/billing-api/pulls/{n}/files` (default `[]`), `POST /repos/acme/billing-api/statuses/{sha}` (201), `GET /repos/acme/billing-api/issues/{n}/comments` (default `[]`), `PATCH /repos/acme/billing-api/issues/comments/{id}` (200). The existing `POST issues/{n}/comments` stub already answers. `sweepTempStubs` runs in `afterEach`. `billing-v2.json`: `GET /billing-v2.yaml` → 200, `Content-Type: application/yaml`, a small OpenAPI body with two operations.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts e2e/parity/v2/previews.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): spec sources and PR preview comment"`

### Task 4: Schedules

- [ ] **Step 1: Write the failing test**

```ts
// schedules.spec.ts
test('a due schedule fires one SCHEDULE run, and an unchanged spec ends without a PR', async ({ page, request }) => {
  // requirePipeline(); UI: Runs > Schedule: enable, preset "daily", skip-if-unchanged on; save
  // scheduleDueNow(sourceId); waitForRun finds a run with trigger SCHEDULE (SUCCESS); listRuns count +1
  // scheduleDueNow(sourceId) again with the same spec: a second SCHEDULE run ends SUCCESS "no changes" (the
  // run's summary), journal has no POST /repos/acme/billing-api/pulls for it
});
test('a schedule save is rejected for a viewer', async ({ browser }) => { /* signInAsViewer; PUT schedule -> 403 */ });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/schedules.spec.ts`

- [ ] **Step 3: Implement** the specs with `scheduleDueNow` and `execSql`. Read the source id with `queryRows("SELECT spec_source_id FROM run_schedules …")` after the UI save. Use the URL source from Task 3 so "unchanged" is a content-hash match. Run the schedule scan by waiting; do not move the clock.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/schedules.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): scheduled runs fire and skip unchanged specs"`

### Task 5: Publishing to npm, PyPI and Maven Central

- [ ] **Step 1: Write the failing test**

```ts
// publishing.spec.ts
test('ON_MERGE npm publish succeeds, and a manual re-publish is SKIPPED', async ({ page, request }) => {
  // requirePipeline(); credential NPM with verdaccioToken() (POST publish-credentials through page.request + xsrfHeaders)
  // target TYPESCRIPT -> NPM, ON_MERGE, enabled (PUT publish-targets); saveConfig with npmScope; run SUCCESS
  // serveTaggedPackage(page, runId, 'acme/billing-api', 'sdk/v<version>', '.emitkit/sdk/typescript/')
  // deliverPullRequest(mergedPullRequestEvent({ headRef: "emitkit/run-<runId>", mergeCommitSha })) -> outcome "tagged"
  // poll GET /projects/{id}/versions until publishes[NPM].status == SUCCEEDED; npmVersions(name) contains the version
  // UI (PUB-09): Versions > Publish > confirm -> chip "npm: Skipped (already published)"
  // the same merge delivered again with a new delivery id creates no second job (publish_jobs count for the run stays 1)
});
test('manual PyPI publish reaches pypiserver', async ({ page }) => {
  // credential PYPI, target PYTHON -> PYPI manual; Versions > Publish; chip "PyPI: Published"; pypiFiles(name) non-empty
});
test('manual Maven Central publish uploads one bundle to the mock', async ({ page }) => {
  test.skip(process.env.E2E_PUBLISH_ONLINE !== '1', 'needs internet for the Jackson dependency');
  // credential MAVEN_CENTRAL: token base64("user:pass"), a throwaway GPG key, passphrase, metadata namespace, gpgKeyId,
  //   licenseName, licenseUrl, developerName; target JAVA -> MAVEN_CENTRAL manual; Versions > Publish
  // chip "Maven Central: Published"; mavenUploads() === 1; the upload carried "Authorization: Bearer <token>"
  // no response, log or screen shows the key block or the passphrase
});
test('the stored credential never returns its secret', async ({ page }) => { /* GET publish-credentials: secretSet true, no token field */ });
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/publishing.spec.ts`

- [ ] **Step 3: Implement** the specs. The throwaway GPG key is generated by the spec at run time (`gpg --batch --quick-generate-key` in a temp `GNUPGHOME`, exported armored, then deleted); nothing is committed. `test.use({ trace: 'off' })` for this file (the credential bodies carry secrets), as `config.spec.ts` does. If the sandbox cannot reach the overlay's `publish-egress` network (no `E2E_SANDBOX_SOCKET`), the file skips through `requirePipeline`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 E2E_PUBLISH_ONLINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/publishing.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): publishing to npm, pypi and maven central"`

### Task 6: v2 outputs in the run files

- [ ] **Step 1: Write the failing test**

```ts
// outputs.spec.ts
test('Postman, mock, React Query and docs outputs appear in the run files', async ({ page, request }) => {
  // requirePipeline(); saveConfig(page, projectId, { outputs: [...current, "POSTMAN", "MOCK_SERVER", "REACT_QUERY", "DOCS_SITE"] })
  // startRun(page, projectId, false) -> waitForRun SUCCESS
  // manifestOf(...) has a ".emitkit/postman/" collection file, ".emitkit/mock/package.json", ".emitkit/react-query/", ".emitkit/docs/"
  // GET /api/v1/runs/{id}/files/.emitkit/postman/<collection>.json parses as JSON with an "info" object
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/outputs.spec.ts`

- [ ] **Step 3: Implement** the test. Take the output enum names and folder names from `frontend/src/lib/api/generated/schema.d.ts` and the generator tickets (GEN-22..25) at implementation time; the names above are placeholders for them. The existing `frontend/e2e/parity/outputs.spec.ts` is a different file; do not touch it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/outputs.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): v2 outputs appear in run files"`

### Task 7: v1 parity suite with every v2 flag on

- [ ] **Step 1: Write the failing test**

No new test. The gate is the existing v1 parity suite, run against a stack with every flag enabled by `e2e.sh up`.

- [ ] **Step 2: Run it — expect FAIL on any v1 regression**

  Run: `E2E_SANDBOX_SOCKET=<sandbox socket> bash deploy/compose/e2e.sh up && cd frontend && E2E_PIPELINE=1 pnpm run test:parity`

- [ ] **Step 3: Implement** nothing new unless a v1 spec fails because of a v2 change. Fix the regression in the owning ticket's code path, not by relaxing the v1 spec, and record the fix in the PR.

- [ ] **Step 4: Run it — expect PASS**

  Run the command from Step 2 until green.

- [ ] **Step 5: Commit**: none unless Step 3 changed a file. If it did: `git commit -m "fix(e2e): v1 parity regression with v2 flags on"`

---

## Concerns (for the PR description)

- **Publish mocks live on the sandbox daemon.** The publish sandbox and Squid run on the sandbox daemon, so the registry mocks run there too (on `publish-egress`) and are read from the host through published ports. The worker never reaches them. Without `E2E_SANDBOX_SOCKET` the publish specs skip.
- **Squid e2e config, no test CA.** Production `squid.conf` stays CONNECT-443 to the allowlist. The e2e overlay adds plain HTTP to three mock hosts only. Keep `squid.e2e.conf` in step with PUB-03's `squid.conf`.
- **Maven needs internet.** The generated Java SDK builds with Jackson, which the mock proxies from `repo1.maven.org`. The maven spec runs only with `E2E_PUBLISH_ONLINE=1`.
- **Test-only fetcher allowlist.** Task 1 relaxes the SSRF guard for listed hosts (review focus 2). It is honoured only under the `e2e` profile and startup fails otherwise. Call it out in review.
- **Cut from the brief to stay under 1000 lines:** a second `REPO_FILE` source run (the URL source covers the per-source layout), the next-five-fire-times assertion (SCH-03's own tests cover it), and a UI SSRF form test (SRC-06's unit tests plus the run-level check cover it).

## Done when

- [ ] All tasks above are committed on `ticket/e2e-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The v1 parity suite passes with every v2 flag on (Task 7).
- [ ] The feature is off by default behind each v2 flag and on when the flag is on. The v2 specs run only with the stack's flags on.
- [ ] PR description lists the test-only config (`emitkit.spec-fetch.test-allowed-hosts` and the registry URLs) and says they are set only in the e2e overlay, under the `e2e` profile.
