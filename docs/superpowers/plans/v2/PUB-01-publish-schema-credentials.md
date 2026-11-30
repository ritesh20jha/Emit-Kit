# PUB-01 · Publishing schema + registry credentials API

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the publishing tables (V21) and the org-admin API that stores registry credentials, encrypted and write-only.

**Lane:** API · **Depends on:** [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md) · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/pub-01`

**Spec:** v2 §6.4 (tables, credentials), §9 (credential endpoints, `PUBLISH_MANAGE`), §4.3 (`@Audited`) · **Flag:** `DIRECT_PUBLISH`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V21__publishing.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/PublishCredential.java`, `ProjectPublishTarget.java`, `PublishJobRecord.java`, `PublishRegistry.java`, `PublishGenerator.java`, `PublishJobStatus.java`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/PublishCredentialRepository.java`, `ProjectPublishTargetRepository.java`, `PublishJobRecordRepository.java`
- Create: `backend/common/src/main/java/dev/emitkit/common/publish/PublishSecrets.java`
- Create: `backend/common/src/main/java/dev/emitkit/common/messaging/PublishJob.java`
- Modify: `backend/common/src/main/java/dev/emitkit/common/messaging/Queues.java` (publish constants)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/Permission.java` (add `PUBLISH_MANAGE`; admin gets it via `RolePermissions`)
- Create: `backend/api-app/src/main/java/dev/emitkit/api/publishing/PublishCredentialController.java`, `PublishCredentialService.java`, `PublishCredentialRequest.java`, `PublishCredentialResponse.java`
- Test: `backend/domain/src/test/java/dev/emitkit/domain/PUB01SchemaIT.java`, `backend/api-app/src/test/java/dev/emitkit/api/publishing/PUB01CredentialsIT.java`

## Interfaces

- **Consumes:** `FeatureFlag.DIRECT_PUBLISH` and `@RequiresFlag` (FLAG-01); `@Audited` (AUD-01); `SecretCipher` and `SecretContext` (`common.secret`); `OrgAccessService.require(orgId, Permission)`; `ErrorCode.VALIDATION_FAILED`, `NOT_FOUND`, `CONFLICT`.
- **Produces:**
  - **Migration `V21__publishing.sql`** (exact):
    ```sql
    CREATE TABLE publish_credentials (
      id            varchar(26)  PRIMARY KEY,
      org_id        varchar(26)  NOT NULL REFERENCES organizations (id),
      registry      varchar(20)  NOT NULL CHECK (registry IN ('NPM','PYPI','MAVEN_CENTRAL')),
      name          varchar(100) NOT NULL,
      secret_enc    text         NOT NULL,
      metadata      jsonb        NOT NULL DEFAULT '{}'::jsonb,
      created_by    varchar(26)  NOT NULL REFERENCES users (id),
      created_at    timestamptz  NOT NULL,
      rotated_at    timestamptz,
      UNIQUE (org_id, name)
    );
    CREATE TABLE project_publish_targets (
      id              varchar(26) PRIMARY KEY,
      project_id      varchar(26) NOT NULL REFERENCES projects (id),
      spec_source_id  varchar(26) NOT NULL,   -- no FK yet: spec_sources arrives in V11 (SRC-01). PUB-02 checks ownership in code.
      generator       varchar(20) NOT NULL CHECK (generator IN ('TYPESCRIPT','PYTHON','JAVA','KOTLIN')),
      credential_id   varchar(26) NOT NULL REFERENCES publish_credentials (id),
      mode            varchar(20) NOT NULL CHECK (mode IN ('ON_MERGE','MANUAL')),
      enabled         boolean     NOT NULL DEFAULT true,
      UNIQUE (spec_source_id, generator)
    );
    CREATE TABLE publish_jobs (
      id            varchar(26)  PRIMARY KEY,
      run_id        varchar(26)  NOT NULL REFERENCES generation_runs (id),
      target_id     varchar(26)  NOT NULL REFERENCES project_publish_targets (id),
      status        varchar(20)  NOT NULL CHECK (status IN ('QUEUED','RUNNING','SUCCEEDED','FAILED','SKIPPED')),
      registry_url  text,
      log_ref       text,
      created_at    timestamptz  NOT NULL,
      finished_at   timestamptz
    );
    CREATE INDEX publish_jobs_run_idx ON publish_jobs (run_id);
    CREATE INDEX publish_jobs_target_idx ON publish_jobs (target_id, created_at DESC);
    ```
  - **Enums (domain):** `PublishRegistry {NPM, PYPI, MAVEN_CENTRAL}`; `PublishGenerator {TYPESCRIPT, PYTHON, JAVA, KOTLIN}` with `PublishRegistry registry()` (TYPESCRIPT→NPM, PYTHON→PYPI, JAVA and KOTLIN→MAVEN_CENTRAL); `PublishJobStatus {QUEUED, RUNNING, SUCCEEDED, FAILED, SKIPPED}` with `isTerminal()` true for the last three. Stored as varchar, `@Enumerated(STRING)`.
  - **Entities (domain):** `PublishCredential` (`secretEnc`, `metadata` JSONB as `String`, `rotatedAt`), `ProjectPublishTarget` (`projectId`, `specSourceId`, `generator`, `credentialId`, `mode`, `enabled`), `PublishJobRecord` (`runId`, `targetId`, `status`, `registryUrl`, `logRef`, `finishedAt`). All extend `BaseEntity`. Repos: `PublishCredentialRepository.findByOrgIdOrderByNameAsc(orgId)`, `ProjectPublishTargetRepository.existsByCredentialId(credentialId)`, `findByProjectId(projectId)`, `PublishJobRecordRepository.findByRunId(runId)`.
  - **Common:** `PublishSecrets(String token, String gpgPrivateKey, String gpgPassphrase)`, JSON via Jackson, `@JsonInclude(NON_NULL)`, unknown properties rejected. Used as the plaintext of `secret_enc`.
  - **Common messaging:** `record PublishJob(String jobId, int attempt) {}` in `dev.emitkit.common.messaging`, sent to `Queues.PUBLISH_EXCHANGE`. Constants in `Queues`:
    `PUBLISH_EXCHANGE = "emitkit.publish"`, `PUBLISH_QUEUE = "publish.jobs"`, `PUBLISH_ROUTING_KEY = "publish"`, `PUBLISH_RETRY_QUEUE = "publish.retry"`, `PUBLISH_DLQ = "publish.dlq"`.
  - **Permission:** `PUBLISH_MANAGE` (admin only, per `RolePermissions`).
  - **Endpoints** (all behind `@RequiresFlag(FeatureFlag.DIRECT_PUBLISH)`, `PUBLISH_MANAGE`):
    - `GET /api/v1/orgs/{orgId}/publish-credentials` → 200 `{"credentials":[CredentialJson]}`
    - `POST /api/v1/orgs/{orgId}/publish-credentials` body `{"registry":"NPM","name":"ci","metadata":{},"secret":{"token":"…"}}` → 201 `CredentialJson`
    - `PUT /api/v1/orgs/{orgId}/publish-credentials/{cid}` body `{"name?","metadata?","secret?"}` → 200 `CredentialJson`. A present `secret` re-encrypts and sets `rotated_at`. Changing `registry` is not allowed.
    - `DELETE /api/v1/orgs/{orgId}/publish-credentials/{cid}` → 204; 409 `CONFLICT` if a target references it.
    - `CredentialJson` = `{"id","registry","name","metadata","secretSet":true,"createdAt","rotatedAt"}`. **Never** contains `secret`, `secret_enc` or any part of the plaintext.
    - Secret shape per registry, checked before encryption (422 → use `VALIDATION_FAILED`, 400): NPM and PYPI require `token`. MAVEN_CENTRAL requires `token`, `gpgPrivateKey`, `gpgPassphrase`, and `metadata.namespace` and `metadata.gpgKeyId`.
  - **Encryption:** `cipher.encrypt(json, new SecretContext("publish_credentials", "secret_enc", credential.getId()))`. The id is set in the `BaseEntity` constructor, so it is known before the first write.

## Tasks

### Task 1: Migration V21 + entities

- [ ] **Step 1: Write the failing test**

```java
@Test void credentialNameUniquePerOrg() { }
@Test void registryCheck_rejectsUnknownValue() { }     // insert 'RUBYGEMS' → DataIntegrityViolation
@Test void targetPairUniquePerSourceAndGenerator() { } // same (spec_source_id, generator) twice → fails
@Test void deleteCredentialReferencedByTarget_isRestricted() { }
@Test void publishJobRecord_defaultsAndStatusCheck() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.PUB01SchemaIT'`

- [ ] **Step 3: Implement**
  - Write `V21__publishing.sql` exactly as in Produces.
  - Entities follow `ProjectConfig` (`@JdbcTypeCode(SqlTypes.JSON)` on `metadata`). Enums `@Enumerated(EnumType.STRING)`.
  - Repos extend `JpaRepository<X, String>`.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :domain:test --tests 'dev.emitkit.domain.PUB01SchemaIT'`

- [ ] **Step 5: Commit** — `git commit -m "feat(domain): publishing schema V21 and entities"`

### Task 2: Common message, queue constants, secret bundle, permission

- [ ] **Step 1: Write the failing test**

```java
@Test void publishQueueNames() { assertThat(Queues.PUBLISH_QUEUE).isEqualTo("publish.jobs"); }
@Test void publishSecrets_roundTripsJson_rejectsUnknownFields() { }
@Test void adminRole_hasPublishManage_memberDoesNot() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :common:test --tests '*PublishSecrets*' :api-app:test --tests '*RolePermissions*'`

- [ ] **Step 3: Implement**
  - Add the five `Queues` constants above. Do not declare RabbitMQ topology here; PUB-04 does that.
  - Add `PublishSecrets` and `PublishJob` as listed in Produces.
  - Add `PUBLISH_MANAGE` to `Permission`. `RolePermissions` already gives ADMIN every value.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(common): publish queue names, secret bundle, PUBLISH_MANAGE"`

### Task 3: Credentials service and controller

- [ ] **Step 1: Write the failing test** (`PUB01CredentialsIT`, Testcontainers Postgres, real `SecretCipher` from the dev Vault stack, `DIRECT_PUBLISH` enabled for the org)

```java
@Test void createCredential_201_storesCiphertextBoundToRow() { }
  // ciphertext decrypts only under SecretContext("publish_credentials","secret_enc",id)
@Test void listCredentials_neverReturnsSecret() { }
  // body contains "secretSet":true and does not contain the token string
@Test void plaintextSecretNeverPersisted() { }
  // raw secret_enc column does not contain the token
@Test void rotate_setsRotatedAt_andReencrypts() { }
@Test void deleteUsedCredential_409() { }
@Test void mavenBundleMissingGpgKey_400() { }
@Test void npmBundleWithoutToken_400() { }
@Test void nonAdmin_403() { }
@Test void flagOff_404() { }
@Test void audit_recordsActionAndFieldNames_notValues() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests 'dev.emitkit.api.publishing.PUB01CredentialsIT'`

- [ ] **Step 3: Implement**
  - `PublishCredentialService`: validates the bundle per registry, builds the `PublishSecrets` JSON, encrypts with the `SecretContext` above, and maps entities to `CredentialJson`. Access check first (`orgAccess.require(orgId, Permission.PUBLISH_MANAGE)`), then the flag from the controller annotation.
  - `PublishCredentialController` under `dev.emitkit.api.publishing`, with the four routes. `POST` and `PUT` and `DELETE` carry `@Audited("publish.credentials_update")` (AUD-01). The audit metadata holds the field names that changed and never the values.
  - Delete: if `ProjectPublishTargetRepository.existsByCredentialId` returns true, throw `AppException(ErrorCode.CONFLICT, ...)`.

- [ ] **Step 4: Run it — expect PASS** (same command)

- [ ] **Step 5: Commit** — `git commit -m "feat(api): publish credentials API, write-only and encrypted"`

---

## Done when

- [ ] All tasks above are committed on `ticket/pub-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] The feature is off by default behind `DIRECT_PUBLISH` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
- [ ] PR description notes that `project_publish_targets.spec_source_id` has no foreign key yet (see Interfaces); PUB-02 checks ownership in code.
