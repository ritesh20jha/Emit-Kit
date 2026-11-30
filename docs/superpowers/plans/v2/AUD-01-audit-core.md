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
- Modify: `backend/api-app/build.gradle.kts` (add the Spring AOP starter; `@Aspect` needs AspectJ weaver on the classpath, and it is not there today)
- Modify: `backend/gradle/libs.versions.toml` (alias for the AOP starter, version from the Boot 4.1.2 BOM; check the BOM for the exact artifact name, `spring-boot-starter-aop` or `spring-boot-starter-aspectj`)
- Modify: `backend/build-logic/src/main/kotlin/emitkit.java-conventions.gradle.kts` (add `options.compilerArgs.add("-parameters")`, so SpEL can refer to method parameters by name)
- Modify: `backend/api-app/src/main/resources/application.yml` (`spring.flyway.placeholders.audit_app_role: ${SPRING_DATASOURCE_USERNAME:emitkit}`)
- Modify: `backend/api-app/src/main/java/dev/emitkit/api/webhooks/GitHubWebhookController.java` (open an audit actor of type `WEBHOOK` around the `@PostMapping("/webhooks/github")` handler)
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
    org_id      varchar(26)  REFERENCES organizations (id),   -- NULL = platform scope (HLT-03)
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

-- Rows cannot be changed or deleted by the app role. ${audit_app_role} is a Flyway placeholder.
REVOKE UPDATE, DELETE, TRUNCATE ON audit_events FROM ${audit_app_role};
GRANT SELECT, INSERT ON audit_events TO ${audit_app_role};

-- Retention runs through this function. It is owned by the migration role, so it can delete
-- although the app role cannot. The app role gets EXECUTE only.
CREATE FUNCTION audit_events_purge(cutoff timestamptz) RETURNS bigint
    LANGUAGE sql SECURITY DEFINER SET search_path = public AS $$
  WITH deleted AS (DELETE FROM audit_events WHERE created_at < cutoff RETURNING 1)
  SELECT count(*) FROM deleted
$$;
REVOKE ALL ON FUNCTION audit_events_purge(timestamptz) FROM PUBLIC;
GRANT EXECUTE ON FUNCTION audit_events_purge(timestamptz) TO ${audit_app_role};
```

- **Produces (domain, `dev.emitkit.domain`):**
  - `public enum AuditActorType { USER, TOKEN, SYSTEM, WEBHOOK }`, stored by name.
  - `@Entity @Table(name = "audit_events") public class AuditEvent extends BaseEntity`, public constructor `AuditEvent(String id, @Nullable String orgId, AuditActorType actorType, @Nullable String actorId, String action, @Nullable String targetType, @Nullable String targetId, Map<String, Object> metadata, @Nullable String ip, @Nullable String userAgent, Instant createdAt)`. `metadata` is `@JdbcTypeCode(SqlTypes.JSON)`. `createdAt` is set by the caller, not by a DB default. Getters for every field.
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
  public static AutoCloseable open(AuditActorType type, @Nullable String actorId);
}
```

  TOK-02 calls `open(TOKEN, tokenId)` in its filter. The webhook controller calls `open(WEBHOOK, null)`. Retention and other jobs use the default, `SYSTEM`.

- **Produces (`AuditScopes`, bean name `auditScopes`):** `String orgOfProject(String projectId)` and `String orgOfRun(String runId)`. Each returns the org id, and throws `AppException(NOT_FOUND)` when the row is missing. Used from SpEL as `@auditScopes.orgOfRun(#runId)`.

- **Produces (`AuditMetadata`):**
  - `public static List<String> changedFields(Map<String, ?> before, Map<String, ?> after)`. Returns the sorted union of keys whose values differ, using `Objects.equals`. It never returns values.
  - `public static Map<String, Object> changed(List<String> fieldNames)`. Returns `{"changedFields": [...]}`.
  - `config.update` uses only these helpers. Its metadata never holds values.

- **Produces (retention):** `AuditRetentionJob` in `dev.emitkit.api.jobs`. `@Scheduled(cron = "0 30 3 * * *", zone = "UTC")` and `@SchedulerLock(name = "audit-retention", lockAtMostFor = "PT30M")`. It runs `select audit_events_purge(:cutoff)` through `JdbcClient`, with `cutoff = now - 365 days`, and logs the count.

- **Produces (configuration):** `AuditConfig` is a `@Configuration` with `@EnableTransactionManagement(order = Ordered.LOWEST_PRECEDENCE - 1)`. The transaction advisor must run outside `AuditAspect`, so that the audit row joins the method's transaction and rolls back with it.

## Tasks

### Task 1: Migration V12 and the entity

- [ ] **Step 1: Write the failing test**

```java
// backend/domain/src/test/java/dev/emitkit/domain/AUD01AuditEventsIT.java
@Test void insertWithNullOrg_storesPlatformRow() { }
@Test void actorTypeOutsideEnum_rejectedByCheck() { }      // SQLSTATE 23514
@Test void appRole_insertAndSelect_allowed() { }
@Test void appRole_updateAndDelete_denied() { }            // SQLSTATE 42501
@Test void purgeFunction_deletesRowsBeforeCutoffOnly() { }
@Test void purgeFunction_callableByAppRole() { }
```

  Bodies: the app role is `audit_test_app`, a login role that exists before Flyway runs (create it in a `FlywayConfigurationCustomizer` or a container init script). Set `spring.flyway.placeholders.audit_app_role=audit_test_app` for this test. Without that, the REVOKE tests would run against the superuser and pass for the wrong reason.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :domain:test --tests '*AUD01AuditEventsIT'`

- [ ] **Step 3: Implement**
  - Write `V12__audit_events.sql` exactly as in Interfaces.
  - Write `AuditActorType`, `AuditEvent` (extends `BaseEntity`, `@JdbcTypeCode(SqlTypes.JSON)` on `metadata`, `@Enumerated(EnumType.STRING)` on `actorType`) and `AuditEventRepository`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(domain): V12 audit_events table, entity and app-role grants"`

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
@Test void webhookRequest_actorIsWebhook() { }              // POST /webhooks/github with a valid signature
@Test void auditRow_visibleOnlyAfterCommit() { }
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AUD01AuditAspectIT'`

- [ ] **Step 3: Implement**
  - Add the AOP starter to `api-app/build.gradle.kts` and the catalog, and add `-parameters` to the Java conventions.
  - Write `Audited`, `AuditAspect` (after-returning, SpEL via `MethodBasedEvaluationContext` with a `BeanFactoryResolver`, so `@auditScopes` resolves), `AuditRecorder` (MANDATORY, actor and request resolution as in Interfaces), `AuditActorContext` (a `ThreadLocal` stack of `(type, id)`; `open` pushes, and the handle pops), and `AuditConfig`.
  - In `GitHubWebhookController`, wrap the handler body in `try (var ignored = AuditActorContext.open(AuditActorType.WEBHOOK, null))`.
  - `application.yml`: add `spring.flyway.placeholders.audit_app_role: ${SPRING_DATASOURCE_USERNAME:emitkit}`.
  - In the PR description, note that the REVOKE is a no-op when the app role owns the tables. Production (`deploy/compose/docker-compose.prod.yml`) uses one role for both today, so the app role must be split before the append-only guarantee holds.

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
- [ ] PR description notes the app-role split required before the REVOKE takes effect in production.
