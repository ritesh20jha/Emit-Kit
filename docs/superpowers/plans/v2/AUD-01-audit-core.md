# AUD-01 · Audit log core: table, @Audited aspect, retention

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the `audit_events` table (V12), the `@Audited` aspect, the `AuditRecorder` for programmatic use, actor resolution, and nightly retention, so every later ticket can record audited actions with one annotation or one call.

**Lane:** CORE · **Depends on:** — · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/aud-01`

**Spec:** v2 §4.3 · **Flag:** none. Rows are written invisibly, and nothing reads them until AUD-03 (behind `AUDIT_LOG`). The v1 actions need the write path before AUD-02 can audit them, so the write path cannot wait for the flag.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/domain/src/main/resources/db/migration/V12__audit_events.sql`
- Create: `backend/domain/src/main/java/dev/emitkit/domain/AuditEvent.java`, `AuditActorType.java`, `AuditEventRepository.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/audit/Audited.java`, `AuditAspect.java`, `AuditRecorder.java`, `AuditActorContext.java`, `AuditScopes.java`, `AuditMetadata.java`, `AuditConfig.java`
- Create: `backend/api-app/src/main/java/dev/emitkit/api/jobs/AuditRetentionJob.java`
- Modify: `backend/api-app/build.gradle.kts` (add the Spring AOP starter; `@Aspect` needs the AspectJ weaver on the classpath, and it is not there today)
- Modify: `backend/gradle/libs.versions.toml` (alias for the AOP starter, version from the Boot 4.1.2 BOM; check the BOM for the exact artifact name: Boot 4 calls it `spring-boot-starter-aspectj`, Boot 3 called it `spring-boot-starter-aop`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/GitHubWebhookController.java` (open an audit actor of type `WEBHOOK` around the `dispatcher.handle(project, event)` call in its private `dispatch` method, so only verified deliveries are attributed)
- Test: `backend/domain/src/test/java/dev/emitkit/domain/AUD01AuditEventsIT.java` (extends `PostgresIT`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AUD01AuditAspectIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AuditMetadataTest.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/jobs/AuditRetentionJobIT.java`

## Interfaces

- **Consumes:** `BaseEntity` (ULID ids), `Organization` (FK target), `EmitKitUser` (session principal, `api.auth`), `GenerationRunRepository` and `ProjectRepository` (for `AuditScopes`), `AppException` / `ErrorCode.NOT_FOUND`, `SchedulerLock` (ShedLock, as in `RetentionJob`), the `PostgresIT` base class.

- **Produces (table, exact):**

```sql
CREATE TABLE audit_events (
    id          varchar(26)  PRIMARY KEY,
    org_id      varchar(26),   -- NULL = platform scope (HLT-03). No FK, see the note below.
    actor_type  varchar(16)  NOT NULL CONSTRAINT audit_events_actor_type_check
                    CHECK (actor_type IN ('USER', 'TOKEN', 'SYSTEM', 'WEBHOOK')),
    actor_id    varchar(255),
    action      varchar(64)  NOT NULL,
    target_type varchar(64),
    target_id   varchar(255),
    metadata    jsonb        NOT NULL DEFAULT '{}'::jsonb,
    ip          varchar(45),
    user_agent  varchar(512),
    created_at  timestamptz  NOT NULL
);
CREATE INDEX audit_events_org_created_idx ON audit_events (org_id, created_at DESC);

-- Append-only guard. It holds for every role, the table owner included, so it protects the
-- table today, when the app connects as the owner (see "Limitation" below).
CREATE FUNCTION audit_events_guard() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
  -- Only audit_events_purge() sets this flag, and only for the rest of its own transaction.
  IF TG_OP = 'DELETE' AND current_setting('emitkit.audit_purge', true) = 'on' THEN
    RETURN OLD;
  END IF;
  RAISE EXCEPTION 'audit_events is append-only (% refused)', TG_OP USING ERRCODE = '42501';
END $$;
CREATE TRIGGER audit_events_no_update_delete BEFORE UPDATE OR DELETE ON audit_events
    FOR EACH ROW EXECUTE FUNCTION audit_events_guard();
CREATE TRIGGER audit_events_no_truncate BEFORE TRUNCATE ON audit_events
    FOR EACH STATEMENT EXECUTE FUNCTION audit_events_guard();

-- Retention goes through this function. It takes no cutoff, so a caller cannot purge recent rows.
CREATE FUNCTION audit_events_purge() RETURNS bigint LANGUAGE plpgsql SECURITY DEFINER
    SET search_path = public AS $$
DECLARE purged bigint;
BEGIN
  PERFORM set_config('emitkit.audit_purge', 'on', true);          -- true = this transaction only
  WITH deleted AS (DELETE FROM audit_events WHERE created_at < now() - interval '365 days' RETURNING 1)
  SELECT count(*) INTO purged FROM deleted;
  PERFORM set_config('emitkit.audit_purge', 'off', true);
  RETURN purged;
END $$;
REVOKE ALL ON FUNCTION audit_events_purge() FROM PUBLIC;
```

  **No foreign key on `org_id`** (v2 §4.3 lists one; this is a deliberate deviation). An audit row must outlive its org, and the append-only trigger would block a cascade anyway. The v1 integration tests also run `organizations.deleteAll()` between tests on a shared database: with an FK, the first audit row (written by AUD-02) would make those 20 v1 test classes fail.

  **Limitation (state it in the PR description).** v2 §4.3 asks that the DB role has no UPDATE/DELETE on the table. That cannot hold yet: `deploy/compose/docker-compose.prod.yml` connects api-app and worker-app as `POSTGRES_USER`, which also owns the tables (and Flyway runs as the same user), and a `REVOKE` aimed at the owner would also break the purge function, which is owned by the same role. This ticket therefore enforces append-only with the triggers above. They stop UPDATE, DELETE and TRUNCATE from any code path, including a bug in the app; they do not stop a connection that is allowed to run DDL (it could drop the trigger). Full enforcement is a **follow-up ops ticket**: a separate non-owner `emitkit_app` role for api-app and worker-app (owner role kept for Flyway via `spring.flyway.user`), `ALTER DEFAULT PRIVILEGES` to give it table rights, `REVOKE UPDATE, DELETE, TRUNCATE ON audit_events FROM emitkit_app` and `GRANT EXECUTE ON FUNCTION audit_events_purge() TO emitkit_app`. The function is already `SECURITY DEFINER` so that follow-up needs no code change.

- **Produces (domain, `dev.emitkit.domain`):**
  - `public enum AuditActorType { USER, TOKEN, SYSTEM, WEBHOOK }`, stored by name.
  - `@Entity @Table(name = "audit_events") public class AuditEvent extends BaseEntity`, public constructor `AuditEvent(String id, @Nullable String orgId, AuditActorType actorType, @Nullable String actorId, String action, @Nullable String targetType, @Nullable String targetId, Map<String, Object> metadata, @Nullable String ip, @Nullable String userAgent, Instant createdAt)`. `metadata` is `@JdbcTypeCode(SqlTypes.JSON)`. `createdAt` is set by the caller, not by a DB default, and truncated to microseconds (as `SdkVersion` does) so keyset pagination in AUD-03 compares equal values. Every column is `updatable = false`. Getters for every field.
  - `public interface AuditEventRepository extends JpaRepository<AuditEvent, String> {}`. AUD-03 adds its queries.

- **Produces (api-app, `dev.emitkit.api.audit`):**

```java
@Target(ElementType.METHOD) @Retention(RetentionPolicy.RUNTIME) @Documented
public @interface Audited {
  String action();                 // e.g. "token.create". Required.
  String targetType() default "";  // "" -> target_type NULL
  String target() default "";      // SpEL -> target_id; "" -> NULL
  String org();                    // SpEL -> org_id. Required. Evaluating to null writes a platform row.
  String metadata() default "";    // SpEL -> Map<String, ?>; "" -> {}
}
```

- **Aspect contract (`AuditAspect`):**
  - `@Aspect @Component @Order(Ordered.LOWEST_PRECEDENCE)`. Advice is `@AfterReturning` on `@annotation(audited)`. A method that throws writes nothing.
  - SpEL sees `#result` (the return value), method parameters by name (`-parameters`), `#a0`-style indexes, and bean references such as `@auditScopes`.
  - Calls `AuditRecorder.record(...)` with the evaluated values. The audited method must already run inside a transaction. `record` is `MANDATORY`, so a call outside a transaction fails.

- **Produces (`AuditRecorder`, `@Component`):**

```java
@Transactional(propagation = Propagation.MANDATORY)
public void record(@Nullable String orgId, String action, @Nullable String targetType,
                   @Nullable String targetId, Map<String, ?> metadata);
```

  Actor resolution, in order: (1) the open `AuditActorContext`, if any; (2) an `EmitKitUser` in the `SecurityContext`, which gives `USER` with `userId`; (3) otherwise `SYSTEM` with `actor_id` NULL. `ip` is `HttpServletRequest.getRemoteAddr()` truncated to 45 characters, and `user_agent` is the `User-Agent` header truncated to 512. Both are NULL when no request is bound. `id` is a new ULID, `created_at` is `Instant.now()`.

- **Produces (`AuditActorContext`):**

```java
public final class AuditActorContext {
  /** Sets the actor for this thread until the returned handle is closed. Closing restores the previous actor. */
  public static Handle open(AuditActorType type, @Nullable String actorId);
  /** Closing does not throw, so callers use plain try-with-resources. */
  public interface Handle extends AutoCloseable { @Override void close(); }
}
```

  TOK-02 calls `open(TOKEN, tokenId)` in its filter. The webhook controller calls `open(WEBHOOK, null)`. Retention and other jobs use the default, `SYSTEM`.

- **Rule for audited methods:** an `@Audited` method must run in a transaction (annotate it `@Transactional`). If it does not, the business change commits first and the audit call then fails, which would leave an unaudited change behind. Programmatic code that is not a service method uses `AuditRecorder.record` inside its own `TransactionTemplate`, in the same transaction as the change.

- **Produces (`AuditScopes`, bean name `auditScopes`):** `String orgOfProject(String projectId)` and `String orgOfRun(String runId)`. Each returns the org id, and throws `AppException(NOT_FOUND)` when the row is missing. Used from SpEL as `@auditScopes.orgOfRun(#runId)`.

- **Produces (`AuditMetadata`):**
  - `public static List<String> changedFields(Map<String, ?> before, Map<String, ?> after)`. Returns the sorted union of keys whose values differ, using `Objects.equals`. It never returns values.
  - `public static Map<String, Object> changed(List<String> fieldNames)`. Returns `{"changedFields": [...]}`.
  - `config.update` uses only these helpers. Its metadata never holds values.

- **Produces (retention):** `AuditRetentionJob` in `dev.emitkit.api.jobs`. `@Scheduled(cron = "0 30 3 * * *", zone = "UTC")` and `@SchedulerLock(name = "audit-retention", lockAtMostFor = "PT30M")`. It runs `select audit_events_purge()` through `JdbcClient` (the 365-day cutoff lives in the function) and logs the count.

- **Produces (configuration):** `AuditConfig` is a `@Configuration` with `@EnableTransactionManagement(proxyTargetClass = true, order = Ordered.LOWEST_PRECEDENCE - 1)` (`proxyTargetClass = true` keeps Boot's default: services are class-proxied; declaring the annotation makes Boot's own one back off). The transaction advisor must run outside `AuditAspect`, so that the audit row joins the method's transaction and rolls back with it.

## Tasks

### Task 1: Migration V12 and the entity

- [ ] **Step 1: Write the failing test**

```java
// backend/domain/src/test/java/dev/emitkit/domain/AUD01AuditEventsIT.java
@Test void insertWithNullOrg_storesPlatformRow() { }
@Test void insertWithOrgIdOfNoOrganization_isAllowed() { }  // no FK: org_id "01NOSUCHORG..." inserts
@Test void actorTypeOutsideEnum_rejectedByCheck() { }      // SQLSTATE 23514
@Test void update_refusedEvenForTableOwner() { }           // UPDATE audit_events SET action='x': SQLSTATE 42501, row unchanged
@Test void delete_refusedEvenForTableOwner() { }           // DELETE ...: SQLSTATE 42501
@Test void truncate_refusedEvenForTableOwner() { }         // TRUNCATE audit_events: SQLSTATE 42501
@Test void purge_deletesRowsOlderThan365DaysOnly() { }     // rows at now-366d and now-364d: select audit_events_purge() returns 1, the 364d row stays
@Test void purge_flagResetAfterCall_deleteRefusedAgain() { } // same transaction: purge, then DELETE -> 42501
@Test void entityRoundTrip_metadataJsonAndMicrosecondCreatedAt() { }
```

  Tests run as the container's owner role, which is the production situation, so they prove the trigger and not a privilege. The `@DataJpaTest` transaction rolls each test back; a refused statement aborts the transaction, so run each refused statement in its own test (as listed).

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*AUD01AuditEventsIT'`

- [ ] **Step 3: Implement**
  - Write `V12__audit_events.sql` exactly as in Interfaces (table, index, guard triggers, purge function; no `REVOKE`/`GRANT` on the table and no Flyway placeholder, because `PostgresIT` tests and `WRK12WiringIT` run the migration without api-app's `application.yml`).
  - Write `AuditActorType`, `AuditEvent` (extends `BaseEntity`, `@JdbcTypeCode(SqlTypes.JSON)` on `metadata`, `@Enumerated(EnumType.STRING)` on `actorType`) and `AuditEventRepository`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V12 audit_events table with append-only guard, entity"`

### Task 2: @Audited aspect, recorder and actor context

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AUD01AuditAspectIT.java
// A test-only @Service with @Transactional methods annotated @Audited, plus a caller that opens a transaction.
@Test void auditedMethod_writesOneRowWithActorTargetAndOrg() { }
@Test void throwingMethod_writesNoRow() { }
@Test void rollbackOfCallerTransaction_removesAuditRow() { }
@Test void recordWithoutTransaction_failsFast() { }        // IllegalTransactionStateException
@Test void nullOrgExpression_writesPlatformRow() { }
@Test void noAuthenticatedUser_actorIsSystemWithNullId() { }
@Test void sessionUser_actorIsUserWithUserId() { }
@Test void openActorContext_overridesSession() { }          // open(TOKEN, "tok1") -> actor_type TOKEN, actor_id "tok1"
@Test void webhookRequest_actorIsWebhook() { }              // POST /webhooks/github (valid signature, as HOOK01WebhookIT signs it) with `WebhookDispatcher` replaced by a @MockitoBean whose handle(...) calls the test audited service: row has actor_type WEBHOOK, actor_id NULL
@Test void auditRow_visibleOnlyAfterCommit() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AUD01AuditAspectIT'`

- [ ] **Step 3: Implement**
  - Add the AOP starter to `api-app/build.gradle.kts` and the catalog. SpEL needs parameter names: the Spring Boot Gradle plugin (applied by `emitkit.spring-app`) already compiles with `-parameters`; `auditedMethod_writesOneRowWithActorTargetAndOrg` uses `#projectId` by name, so a missing flag fails that test.
  - Write `Audited`, `AuditAspect` (after-returning, SpEL via `MethodBasedEvaluationContext` with a `BeanFactoryResolver`, so `@auditScopes` resolves), `AuditRecorder` (MANDATORY, actor and request resolution as in Interfaces), `AuditActorContext` (a `ThreadLocal` stack of `(type, id)`; `open` pushes, and the handle pops), and `AuditConfig`.
  - In `GitHubWebhookController.dispatch(...)`, wrap `dispatcher.handle(project, event)` in `try (var ignored = AuditActorContext.open(AuditActorType.WEBHOOK, null))`.
  - In the PR description, state the **Limitation** from Interfaces and name the follow-up ops ticket (non-owner app role).

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): @Audited aspect, AuditRecorder and actor context"`

### Task 3: Metadata helper, scopes and retention job

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AuditMetadataTest.java
@Test void configUpdate_recordsFieldNamesNotValues() {
  Map<String, Object> before = Map.of("languages", List.of("typescript"), "aiKey", "sk-old-value");
  Map<String, Object> after = Map.of("languages", List.of("typescript", "python"), "aiKey", "sk-new-value");
  assertThat(AuditMetadata.changedFields(before, after)).containsExactly("aiKey", "languages");
  String json = objectMapper.writeValueAsString(AuditMetadata.changed(AuditMetadata.changedFields(before, after)));
  assertThat(json).doesNotContain("sk-old-value").doesNotContain("sk-new-value").doesNotContain("typescript");
}
@Test void changedFields_unionOfKeysSortedAndIgnoresEqualValues() { }
@Test void changed_wrapsNamesUnderChangedFields() {
  assertThat(AuditMetadata.changed(List.of("a", "b"))).isEqualTo(Map.of("changedFields", List.of("a", "b")));
}
```

```java
// backend/api-app/src/test/java/dev/emitkit/api/jobs/AuditRetentionJobIT.java
@Test void retention_deletesRowsOlderThanOneYear() { }
@Test void retention_keepsRowsNewerThanCutoff() { }
@Test void retention_skipsWhenLockHeldElsewhere() { }     // ShedLock
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AuditMetadataTest' --tests '*AuditRetentionJobIT'`

- [ ] **Step 3: Implement**
  - Write `AuditMetadata` and `AuditScopes` (`@Component("auditScopes")`, using `GenerationRunRepository` and `ProjectRepository`).
  - Write `AuditRetentionJob` as in Interfaces. It follows `RetentionJob`'s shape.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit metadata helper, scopes and nightly retention"`

---

## Done when

- [ ] All tasks above are committed on `ticket/aud-01`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite.
- [ ] No flag. Rows are written with every flag off, and nothing user-visible changes.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the `@Audited` attributes, `AuditRecorder.record` signature, `AuditActorContext.open`, `AuditScopes` bean names, `AuditMetadata` helpers, and the table as written.
- [ ] PR description states the limitation (append-only is trigger-enforced; the non-owner app role is a follow-up ops ticket) and the no-FK decision.
