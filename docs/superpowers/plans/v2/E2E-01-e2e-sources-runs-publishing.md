# E2E-01 · E2E: sources, schedules, previews, publishing

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Prove the v2 run and publishing features end to end on the parity stack: a second and a URL spec source, scheduled runs, PR previews, registry publishing to Verdaccio, pypiserver and a Maven Central mock, and a v2 output in the run files.

**Lane:** WEB · **Depends on:** [SRC-09](SRC-09-web-sources-settings.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [SCH-02](SCH-02-scheduler.md), [SCH-03](SCH-03-web-schedule-panel.md), [PRV-02](PRV-02-pr-preview-pipeline.md), [PRV-03](PRV-03-web-pr-previews.md), [PUB-05](PUB-05-publish-pypi.md), [PUB-06](PUB-06-publish-maven-central.md), [PUB-09](PUB-09-web-versions-publish.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md), [GEN-31](GEN-31-template-overrides-pipeline.md), [CFG-02](CFG-02-web-config-v2.md), [GEN-22](GEN-22-postman-generator.md), [GEN-23](GEN-23-mock-server-generator.md), [GEN-24](GEN-24-react-query-generator.md), [GEN-25](GEN-25-docs-site-generator.md) · **Size budget:** ~800 changed lines (hard limit 1000; keep JSON mappings compact) · **Branch:** `ticket/e2e-01`

**Spec:** v2 §1 exit criteria 2 and 3 (every feature has end-to-end coverage; the v1 Playwright suite and parity checklist still pass with all v2 flags on) · **Flag:** every v2 flag on (the stack enables them; see Task 2)

**Global constraints & review focus:** see [README](README.md). They apply to every task below. Review focus 2 applies to the URL source: the SSRF guard stays on for every host except the test allowlist (Task 1).

---

## Files

- Create: `frontend/e2e/parity/v2/support/registries.ts` (HTTP reads of Verdaccio, pypiserver and the Maven mock; the Verdaccio user and token)
- Create: `frontend/e2e/parity/v2/sources.spec.ts`
- Create: `frontend/e2e/parity/v2/schedules.spec.ts`
- Create: `frontend/e2e/parity/v2/previews.spec.ts`
- Create: `frontend/e2e/parity/v2/publishing.spec.ts`
- Create: `frontend/e2e/parity/v2/outputs.spec.ts`
- Create: `deploy/compose/e2e/spec-mock/mappings/billing-v2.json` (the URL spec, served by WireMock)
- Create: `deploy/compose/e2e/maven-mock/mappings/central.json` (Central Portal and repo1 stubs)
- Create: `deploy/compose/e2e/wiremock/mappings/pulls.json` (PR files, commit statuses, PR comments on the GitHub mock)
- Modify: `deploy/compose/docker-compose.e2e.yml` (services `spec-mock`, `maven-mock`, `verdaccio`, `pypiserver`; worker env)
- Modify: `deploy/compose/e2e.sh` (enable every v2 flag after the stack is healthy, if not already done by E2E-02)
- Modify: `frontend/e2e/parity/support/db.ts` (add `execSql`, see Task 2; if E2E-02 added it first, reuse it)
- Modify: `backend/common/src/main/java/dev/emitkit/common/http/SafeHttpFetcher.java` and its configuration bean (test allowlist, Task 1)
- Test: `backend/common/src/test/java/dev/emitkit/common/http/SafeHttpFetcherTest.java` (one test added)

`frontend/playwright.config.ts` needs no change: the `parity` project already matches `parity/**/*.spec.ts`, and `E2E_PARITY=1` runs it one file at a time.

## Interfaces

- **Consumes:**
  - From the v2 backend and web tickets: the spec-source API and UI (SRC-02, SRC-09), URL fetch (SRC-07), schedule API and job (SCH-01, SCH-02) and panel (SCH-03), PR preview trigger and pipeline (PRV-01, PRV-02) and toggle (PRV-03), publish targets (PUB-02), publish jobs and versions (PUB-07), publishing pages (PUB-08, PUB-09), publishers (PUB-04 npm, PUB-05 pypi, PUB-06 maven), and the output kinds from CFG-01/CFG-02.
  - Existing e2e helpers in `frontend/e2e/parity/support/`: `login`, `acmeOrgId`, `openSharedProject`, `createExistingProject`, `removeProjectFor`, `saveConfig`, `startRun`, `manifestOf`, `runFacts`, `requests` / `onlyRequest` / `bodyOf` / `resetJournal` (mockJournal.ts), `addMapping` / `removeMapping` / `sweepTempStubs` (mockStubs.ts), `requirePipeline`, `listRuns`, `waitForRun`, `webhookSecret`, `deliverPush`, `deliverPullRequest`, `mergedPullRequestEvent`, `pushEvent`, `queryRows` / `ulid` / `sqlString` (db.ts).
  - The WireMock GitHub mock (port 8089 on the host, `github` service): `GET /repos/{repo}/pulls/{n}/files` and PR comment routes come from Task 3's `pulls.json`.
  - New services (Task 2): `verdaccio` (host `127.0.0.1:4873`), `pypiserver` (host `127.0.0.1:8084`), `maven-mock` (WireMock, host `127.0.0.1:8090`, admin under `/__admin`), `spec-mock` (WireMock on the `app` network only, reached as `http://spec-mock:8080`).
  - PUB-03's publish egress compose reads `PUBLISH_ALLOWLIST` (the Squid allowlist). PUB-06 reads `emitkit.publish.maven-central.base-url` and `repo-url`. PUB-04 and PUB-05 hard-code `registry.npmjs.org` and `upload.pypi.org` today, so they need a configurable registry URL before this suite can point them at the mocks (see Concerns).
- **Produces:**
  - `frontend/e2e/parity/v2/support/registries.ts`:
    - `verdaccioToken(): Promise<string>`: `PUT http://127.0.0.1:4873/-/user/org.couchdb.user:e2e-publisher` with `{"name":"e2e-publisher","password":"e2e-publisher-pass"}`; returns the `token` field of the response. Used as the npm credential token.
    - `npmPackage(name: string): Promise<{versions: Record<string, unknown>}>` (GET on Verdaccio).
    - `pypiFiles(name: string): Promise<string[]>` (lists the `simple` index links).
    - `mavenUploads(): Promise<number>` (POST requests to `/api/v1/publisher/upload` in the maven-mock journal).
    - `scheduleDueNow(sid: string): Promise<void>`: `execSql` sets `next_fire_at = now() - interval '1 minute'` on `run_schedules` for the source, so the next scheduler tick fires it. The clock is not moved; the row is made due.
  - Stack services in `docker-compose.e2e.yml`: `verdaccio`, `pypiserver`, `maven-mock`, `spec-mock`, each on `app` (and `emitkit-publish` for the publish path, through Squid).
  - Test-only config (Task 1): `emitkit.spec-fetch.test-allowed-hosts` (list, default empty). A host in this list skips the blocked-address check; the DNS-pinned connection still applies, and `http` is accepted for it.

## Tasks

### Task 1: Test-only host allowlist for the spec fetcher

- [ ] **Step 1: Write the failing test**

```java
// SafeHttpFetcherTest (one new test; the existing SRC-06 tests stay unchanged)
@Test void allowedTestHost_privateAddress_fetchedOverHttp() {
  // policy: allowedHosts = {"spec-mock"}, resolver "spec-mock" -> 172.20.0.5 (private), body served by WireMock
  // expect: 200 body returned; the request connected to 172.20.0.5 (the first resolved address)
}
@Test void otherHost_privateAddress_stillBlocked() {
  // "internal.test" -> 10.0.0.5, not in the allowlist -> SPEC_FETCH_BLOCKED
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :common:test --tests '*SafeHttpFetcherTest*'`

- [ ] **Step 3: Implement**
  - `SafeHttpFetcher`: add a `Set<String> testAllowedHosts` field (empty by default) and a `create(boolean allowHttp, Set<String> testAllowedHosts)` overload. For a hostname in the set: skip the `BlockedAddresses` check for its resolved addresses and accept `http`. The resolve-once and connect-to-resolved-address behaviour is unchanged.
  - The configuration bean that calls `SafeHttpFetcher.create` (find it with `grep -rn "SafeHttpFetcher.create" backend`) binds `emitkit.spec-fetch.test-allowed-hosts` as a `List<String>`, defaulting to empty.
  - This is a deliberate exception to review focus 2. Mention it in the PR description, and keep the list empty in every non-e2e profile.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :common:test`

- [ ] **Step 5: Commit**: `git commit -m "feat(common): test-only host allowlist for the spec fetcher"`

### Task 2: Stack services, flags and the registry helpers

- [ ] **Step 1: Write the failing test**

```ts
// frontend/e2e/parity/v2/sources.spec.ts (first test, written before the stack changes)
import { expect, test } from '@playwright/test';
import { verdaccioToken, pypiFiles, mavenUploads } from './support/registries';

test('the registry mocks answer on their host ports', async () => {
  expect(await verdaccioToken()).toMatch(/\S+/);            // Verdaccio up, user created
  expect(await pypiFiles('nothing-here')).toEqual([]);      // pypiserver up, empty index
  expect(await mavenUploads()).toBe(0);                     // maven-mock admin up
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts -g "registry mocks"`

- [ ] **Step 3: Implement**
  - `docker-compose.e2e.yml`:
    - `verdaccio`: image `verdaccio/verdaccio:6` (pin the exact 6.x tag at implementation time), `ports: ["127.0.0.1:4873:4873"]`, `networks: [app, egress]`. Config: an `htpasswd` auth plugin with `$authenticated` allowed to publish. No anonymous write.
    - `pypiserver`: image `pypiserver/pypiserver:<pinned 2.x tag>`, command `run -P . -a . /data/packages`, `ports: ["127.0.0.1:8084:8080"]`, `networks: [app, egress]`.
    - `maven-mock`: image `wiremock/wiremock:3.13.2` (same pin as `github`), `command: ["--global-response-templating", "--port", "8080"]`, `ports: ["127.0.0.1:8090:8080"]`, mappings `./e2e/maven-mock/mappings`, `networks: [app, egress]`.
    - `spec-mock`: WireMock, mappings `./e2e/spec-mock/mappings`, `networks: [app]` only (no egress).
    - `worker`: `EMITKIT_SPEC_FETCH_TEST_ALLOWED_HOSTS: spec-mock`, and the registry base URLs set to `http://verdaccio:4873`, `http://pypiserver:8080`, `http://maven-mock:8080` with `EMITKIT_PUBLISH_MAVEN_CENTRAL_BASE_URL: http://maven-mock:8080` and `EMITKIT_PUBLISH_MAVEN_CENTRAL_REPO_URL: http://maven-mock:8080/maven2`. The npm and PyPI URLs are added once PUB-04 and PUB-05 expose them (Concerns). Add the three hosts to `PUBLISH_ALLOWLIST` on the publish egress proxy.
  - `deploy/compose/e2e/maven-mock/mappings/central.json`: `POST /api/v1/publisher/upload` → 201 body `dep-e2e-1`; `POST /api/v1/publisher/status` → `{"deploymentState":"PUBLISHED"}`; `GET /maven2/**` → 404 (so the first publish is not skipped by the pre-check). Keep one file.
  - `deploy/compose/e2e.sh`: after `compose up -d --wait`, enable every flag: `docker exec emitkit-e2e-postgres-1 sh -c 'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -v ON_ERROR_STOP=1 -c "UPDATE feature_flags SET enabled = true"'`. Comment: the v1 parity suite runs with every v2 flag on.
  - `db.ts`: `export function execSql(sql: string): void` using `docker exec -i … psql … -v ON_ERROR_STOP=1` with the SQL on stdin, same error handling as `queryRows` (the error never echoes the SQL). Document it as the only writing helper.
  - `support/registries.ts`: the helpers listed in **Produces**. Use `fetch` against `127.0.0.1` ports.

- [ ] **Step 4: Run it — expect PASS**

  Run: `bash deploy/compose/e2e.sh up` then `cd frontend && E2E_PARITY=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts -g "registry mocks"`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): registry and spec mock services for v2 parity specs"`

### Task 3: Sources and PR previews

- [ ] **Step 1: Write the failing test**

```ts
// sources.spec.ts
test('a URL source is fetched and generates its own output paths', async ({ page, request }) => {
  // requirePipeline(); login; open the shared project (openSharedProject, repo acme/billing-api)
  // UI: Settings > Spec sources > Add source: name "billing-v2", kind URL, URL http://spec-mock:8080/billing-v2.yaml
  // Trigger a run for source billing-v2 (TriggerButtons with ?source=billing-v2)
  // waitForRun(request, projectId, 'SUCCESS'); manifestOf(...) paths start with "billing-v2/sdk/typescript/"
  // default source files still at sdk/typescript/ (v1 layout unchanged)
});
test('a second REPO_FILE source generates into its own folder', async ({ page, request }) => {
  // same flow with spec path openapi/billing-admin.yaml; paths start with "billing-admin/"
});
test('an SSRF target is refused with SPEC_FETCH_BLOCKED', async ({ page }) => {
  // URL http://169.254.169.254/latest/meta-data/ -> the source form or the run shows SPEC_FETCH_BLOCKED
});
test('PR preview: opening a PR creates one comment, then synchronize updates it', async ({ request }) => {
  // requirePipeline(); PUT project pr_previews ON through the UI toggle (PRV-03)
  // addMapping GET /repos/acme/billing-api/pulls/7/files -> ["openapi/billing.yaml"]
  // deliverPullRequest(action "opened", head sha A) -> outcome status "queued", trigger PR_PREVIEW, dryRun true
  // journal: exactly one POST /repos/acme/billing-api/issues/7/comments containing "<!-- emitkit:preview -->"
  // deliverPullRequest(action "synchronize", head sha B) with a stub returning that comment id from GET comments
  // journal: one PATCH .../issues/comments/{id}; still one POST; no tag or push (GET/POST refs absent from journal)
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts e2e/parity/v2/previews.spec.ts`

- [ ] **Step 3: Implement** the specs above. The preview test uses `pulls.json` (Task 3 mapping, added to `deploy/compose/e2e/wiremock/mappings/`): `GET /repos/{repo}/pulls/{n}/files`, `POST /repos/{repo}/statuses/{sha}` and `GET/POST /repos/{repo}/issues/{n}/comments` as stateless stubs (the comment list returns `[]` by default). The update case adds a temporary stub with `addMapping` for the list, so the marker comment is found. Use `sweepTempStubs` in `afterEach`.
  - `billing-v2.json` under `deploy/compose/e2e/spec-mock/mappings/`: `GET /billing-v2.yaml` → 200 with a small OpenAPI body (two operations), `Content-Type: application/yaml`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/sources.spec.ts e2e/parity/v2/previews.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): spec sources and PR preview comment"`

### Task 4: Schedules

- [ ] **Step 1: Write the failing test**

```ts
// schedules.spec.ts
test('a due schedule fires one SCHEDULE run', async ({ page, request }) => {
  // requirePipeline(); UI: Runs > Schedule: enable, preset "daily", skip-if-unchanged on; save
  // scheduleDueNow(sid); waitForRun(...) finds a run with trigger SCHEDULE; listRuns count +1
});
test('a second fire with no spec change ends SUCCESS "no changes" without a PR', async ({ request }) => {
  // scheduleDueNow(sid) again; the run finishes SUCCESS with summary "no changes";
  // journal: no POST /repos/acme/billing-api/pulls
});
test('the next five fire times are shown and move after a save', async ({ page }) => {
  // five <li> entries in the preview list, strictly increasing times
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/schedules.spec.ts`

- [ ] **Step 3: Implement** the specs with `scheduleDueNow` from `registries.ts` and the `execSql` helper. Read the schedule id with `queryRows` (`SELECT id FROM run_schedules WHERE spec_source_id = …`). Keep the URL source in these tests so `skip_if_unchanged` applies to a source whose content hash is unchanged.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/schedules.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): scheduled runs fire and skip unchanged specs"`

### Task 5: Publishing to npm, PyPI and Maven Central

- [ ] **Step 1: Write the failing test**

```ts
// publishing.spec.ts
test('ON_MERGE npm publish succeeds, and re-publish is SKIPPED', async ({ page, request }) => {
  // requirePipeline(); credential: npm, token from verdaccioToken() (POST publish-credentials)
  // target: TS -> NPM, ON_MERGE, enabled (PUT publish-targets); npmScope set in config
  // deliverPullRequest(mergedPullRequestEvent({ headRef: "emitkit/run-<runId>", mergeCommitSha })) -> outcome "tagged"
  // waitForRun-style poll on GET /api/v1/projects/{id}/publish-jobs? -> use the versions endpoint publishes[] until SUCCEEDED
  // npmPackage(scope/name) has version 1.x.y
  // UI (PUB-09): Versions > Publish > confirm -> chip "npm: Skipped (already published)"
});
test('manual PyPI publish reaches pypiserver', async ({ page }) => {
  // credential pypi, target PY -> PYPI manual; Versions > Publish; chip "PyPI: Published"; pypiFiles(name) non-empty
});
test('manual Maven Central publish uploads one bundle to the mock', async ({ page }) => {
  // credential maven (token, a test GPG key, passphrase, metadata `namespace`, `gpgKeyId`, `licenseName`, `licenseUrl`, `developerName`)
  // target JAVA -> MAVEN_CENTRAL manual; Versions > Publish; chip "Maven Central: Published"; mavenUploads() === 1
  // the upload was made with the mock's Bearer token; the journal redacts "secret" but never shows the key block
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/publishing.spec.ts`

- [ ] **Step 3: Implement** the three specs. The test GPG key is a throwaway key generated at `e2e.sh up` into `e2e-secrets/` (not committed) and read by the spec through the same path; if the setup is too heavy for the budget, use an ASCII key committed under `frontend/e2e/parity/v2/support/fixtures/` with a note that it is a test key. Credentials are created through the API with `saveConfig`-style helpers (`page.request.post` with `xsrfHeaders`).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/publishing.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): publishing to npm, pypi and maven central"`

### Task 6: A v2 output in the run files

- [ ] **Step 1: Write the failing test**

```ts
// outputs.spec.ts
test('Postman, mock, React Query and docs outputs appear in the run files', async ({ page, request }) => {
  // requirePipeline(); saveConfig(page, projectId, { outputs: [...existing, "POSTMAN", "MOCK", "REACT_QUERY", "DOCS_SITE"] })
  // startRun(page, projectId, false) -> waitForRun SUCCESS
  // manifestOf(...) includes "postman/" collection file, "mock/" with package.json, "react-query/", "docs/"
  // the Postman collection parses as JSON and has an "info" object
});
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/outputs.spec.ts`

- [ ] **Step 3: Implement** the test. The output enum names are the ones CFG-01 defines; take them from `frontend/src/lib/api/generated/schema.d.ts` at implementation time. Fetch the collection through the run files endpoint (`GET /api/v1/runs/{id}/files/{path}`, the existing run-files route).

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd frontend && E2E_PARITY=1 E2E_PIPELINE=1 pnpm exec playwright test --project=parity e2e/parity/v2/outputs.spec.ts`

- [ ] **Step 5: Commit**: `git commit -m "test(e2e): v2 outputs appear in run files"`

### Task 7: v1 parity suite with every v2 flag on

- [ ] **Step 1: Write the failing test**

No new test. The gate is the existing v1 parity suite, run against a stack with every flag enabled by `e2e.sh up`.

- [ ] **Step 2: Run it — expect FAIL on any v1 regression**

  Run: `bash deploy/compose/e2e.sh up && cd frontend && E2E_PIPELINE=1 pnpm run test:parity`

- [ ] **Step 3: Implement** nothing new unless a v1 spec fails because of a v2 change. Fix the regression in the owning ticket's code path, not by relaxing the v1 spec, and record the fix in the PR.

- [ ] **Step 4: Run it — expect PASS**

  Run the command from Step 2 until green.

- [ ] **Step 5: Commit**: none unless Step 3 changed a file. If it did: `git commit -m "fix(e2e): v1 parity regression with v2 flags on"`

---

## Concerns (for the PR description)

- **Registry URLs are not configurable yet.** PUB-04 writes `registry.npmjs.org` into `.npmrc` and PUB-05 uses `upload.pypi.org`. Both need a base-URL property (for example `emitkit.publish.npm.registry-url`, `emitkit.publish.pypi.repository-url`) before Verdaccio and pypiserver can be targeted. This ticket cannot add them without editing those tickets.
- **Proxy port and scheme.** PUB-03's Squid allows only `CONNECT` to port 443. The mocks here serve plain HTTP, so a publish through the proxy would be refused. Decision for the PR: serve the three registry mocks over HTTPS with a self-signed CA, and bake that CA into the e2e toolchain image (`NODE_EXTRA_CA_CERTS`, `SSL_CERT_FILE`, `PIP_CERT`, and the Java truststore for Gradle). The alternative is a test-only Squid port list, which weakens the egress rule even in e2e.
- **Two daemons.** The publish egress network lives on the sandbox daemon (`E2E_SANDBOX_SOCKET`), not necessarily on the app daemon where these mocks run. The publish specs need the mocks reachable from the sandbox daemon's network. The PR must state how it is wired, or the publish specs stay skipped (`requirePipeline` plus a `E2E_PUBLISH=1` gate).
- **Test-only fetcher allowlist.** Task 1 relaxes the SSRF guard for listed hosts (review focus 2). Keep it empty outside the e2e overlay and call it out in review.
- **Test GPG key.** A throwaway key is committed under `frontend/e2e/parity/v2/support/fixtures/` and labelled as a test key, or generated at `e2e.sh up` into the gitignored `e2e-secrets/`. Pick one in the PR.

## Done when

- [ ] All tasks above are committed on `ticket/e2e-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The v1 parity suite passes with every v2 flag on (Task 7).
- [ ] The feature is off by default behind each v2 flag and on when the flag is on. The v2 specs run only with the stack's flags on.
- [ ] PR description lists the test-only config (`emitkit.spec-fetch.test-allowed-hosts` and the registry URLs) and says they are set only in the e2e overlay.
