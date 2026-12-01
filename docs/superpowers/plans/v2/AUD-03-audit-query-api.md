# AUD-03 · Audit query API + CSV export

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An admin-only, keyset-paginated audit query endpoint with filters, and a CSV export of every matching row, behind `AUDIT_LOG`.

**Lane:** API · **Depends on:** [AUD-01](AUD-01-audit-core.md), [FLAG-01](FLAG-01-feature-flags.md) · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/aud-03`

**Spec:** v2 §4.3 UI, §9 · **Flag:** `AUDIT_LOG`

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Modify: `backend/api-app/src/main/java/dev/emitkit/api/access/Permission.java` (add `AUDIT_VIEW`). `RolePermissions` gives ADMIN `Permission.values()`, so the admin-only rule needs no change there.
- Create: `backend/api-app/src/main/java/dev/emitkit/api/audit/AuditController.java`, `AuditQueryService.java`, `AuditQuery.java`, `AuditCursor.java`, `AuditEventView.java`, `AuditCsvWriter.java`
- Modify: `backend/api-app/src/test/java/dev/emitkit/api/access/RolePermissionsTest.java` (add the `AUDIT_VIEW` rows: `ADMIN, AUDIT_VIEW, true`, `EDITOR, AUDIT_VIEW, false`, `VIEWER, AUDIT_VIEW, false`; the existing `adminHasEverything` test keeps passing)
- Modify: `frontend/openapi.json` and `frontend/src/lib/api/generated/schema.d.ts` (regenerate with `scripts/export-openapi.sh`)
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AUD03AuditQueryIT.java`
- Test: `backend/api-app/src/test/java/dev/emitkit/api/audit/AuditCsvWriterTest.java`

## Interfaces

- **Consumes:** `AuditEvent`, `AuditActorType` and `audit_events` (AUD-01); `OrgAccessService.require(orgId, Permission)`; `Page<T>` (`api.common`, fields `items` and `nextCursor`); `@RequiresFlag(FeatureFlag.AUDIT_LOG)` as FLAG-01 defines it (the route has `{orgId}`, so the flag resolves the org from the path); `FlagTestSupport` / `FlagSwitch` (FLAG-01 test tree) to switch the flag in ITs; `AppException` with `ErrorCode.VALIDATION_FAILED`; the app's `JsonMapper` (`tools.jackson.databind.json.JsonMapper`) for the `metadata` column.

- **Produces: `GET /api/v1/orgs/{orgId}/audit`**

  Query parameters:

  | Name | Meaning |
  |---|---|
  | `actor` | exact match on `actor_id` |
  | `action` | exact match on `action` |
  | `targetType` | exact match on `target_type` |
  | `targetId` | exact match on `target_id` |
  | `from` | ISO-8601 instant, inclusive, on `created_at` |
  | `to` | ISO-8601 instant, exclusive, on `created_at` |
  | `cursor` | opaque, from the previous page |
  | `limit` | 1 to 200, default 50 |

  - **200 JSON** body: `Page<AuditEventView>`, which is `{"items": [...], "nextCursor": "..." | null}`.
  - `AuditEventView`: `{"id", "createdAt", "actorType", "actorId", "action", "targetType", "targetId", "metadata", "ip", "userAgent"}`. `createdAt` is an ISO-8601 UTC string. `metadata` is a JSON object. Nullable fields are `null`.
  - Ordering is `created_at DESC, id DESC`. Cursor is `base64url("<createdAt ISO-8601>|<id>")`, and the next page is `WHERE (created_at, id) < (:c, :id)`. Rows can share a `created_at`, so the `id` tie-break is what keeps pages contiguous. Every query has `org_id = :orgId`, so a caller never sees another org's rows or the platform rows (`org_id IS NULL`); a cursor from another org simply continues in this org.
  - **400 VALIDATION_FAILED**: `limit` out of range, `from` later than `to`, unparseable `from`/`to`/`cursor` (message `cursor is malformed`).
  - **Permission**: `Permission.AUDIT_VIEW`. ADMIN only. A non-member gets 404 from `OrgAccessService`. An editor or viewer gets **403 FORBIDDEN**.
  - **Flag**: `@RequiresFlag(FeatureFlag.AUDIT_LOG)` on the controller. Off gives **404 NOT_FOUND**.

- **Produces: `GET /api/v1/orgs/{orgId}/audit?format=csv`**
  - Same filters. `cursor` and `limit` are ignored. Every matching row is returned.
  - **200**, `Content-Type: text/csv; charset=utf-8`, `Content-Disposition: attachment; filename="audit-{orgId}.csv"`.
  - Streamed with `StreamingResponseBody`, read in batches of 500 by the keyset above.
  - Header row, exactly: `id,created_at,actor_type,actor_id,action,target_type,target_id,metadata,ip,user_agent`
  - RFC 4180: CRLF line endings. A cell is wrapped in `"` when it holds `,`, `"`, CR or LF, and inner `"` is doubled.
  - Formula injection: a cell whose first character is `=`, `+`, `-`, `@`, tab or CR gets a `'` prefix before quoting. Applied to every cell, including `ip` and `user_agent`, which a client controls. (Tab and CR go beyond the brief's `=+-@`; the OWASP CSV-injection list includes them.)
  - `metadata` is written as its JSON text. `created_at` is ISO-8601 UTC.

## Tasks

### Task 1: Permission and the JSON query

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AUD03AuditQueryIT.java
// Class setup: @Import(FlagTestSupport.class); @BeforeEach flags.resetAll() then flags.set(AUDIT_LOG, true).
// Rows are inserted through AuditEventRepository with fresh org ids per test (audit rows cannot be deleted, so no cleanup).
@Test void listAsAdmin_newestFirst() { }
@Test void keysetPagination_fiveRowsLimitTwo_pagesAreContiguous() { }  // 2, 2, 1; no duplicates
@Test void filterByActorActionTargetType_andTargetId_exactMatch() { }
@Test void fromInclusive_toExclusive() { }
@Test void fromAfterTo_returns400() { }
@Test void limitZero_returns400() { }
@Test void malformedCursor_returns400WithMessage() { }
@Test void sameCreatedAtOnManyRows_idTieBreakKeepsPagesContiguous() { }  // 5 rows with one timestamp, limit 2
@Test void otherOrgRowsAndPlatformRows_neverReturned() { }  // rows for org B and an org_id NULL row exist; org A's list holds only A's
@Test void editorRole_returns403() { }
@Test void nonMember_returns404() { }
@Test void flagOff_returns404() { }                       // AUDIT_LOG off (FlagSwitch.set(AUDIT_LOG, false)): 404 NOT_FOUND, also for an admin
@Test void flagAllowlistedForOtherOrgOnly_returns404() { }  // allowOrgs(AUDIT_LOG, B): org A -> 404, org B -> 200
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*AUD03AuditQueryIT'`

- [ ] **Step 3: Implement**
  - Add `AUDIT_VIEW` to `Permission`.
  - `AuditQueryService.list(orgId, AuditQuery, cursor, limit)` builds one SQL string with optional predicates (named parameters only, never concatenated values), `org_id = :orgId`, the keyset predicate `(created_at, id) < (:cursorAt, :cursorId)` (bind `cursorAt` as `Timestamp.from(instant)`; AUD-01 stores microsecond-truncated times, so the round trip through the cursor is exact), `ORDER BY created_at DESC, id DESC LIMIT :limit + 1`. The extra row sets `nextCursor`. Read `metadata` with `rs.getString` and parse it with the `JsonMapper` into a `Map`; the same query function serves the CSV batches (`limit 500`).
  - `AuditController` has `@RequestMapping("/api/v1/orgs/{orgId}/audit")` and `@RequiresFlag(FeatureFlag.AUDIT_LOG)`. It calls `orgAccess.require(orgId, Permission.AUDIT_VIEW)`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit query endpoint with keyset pagination"`

### Task 2: CSV export

- [ ] **Step 1: Write the failing test**

```java
// backend/api-app/src/test/java/dev/emitkit/api/audit/AuditCsvWriterTest.java
@Test void header_isExactColumnList() { }
@Test void crlfLineEndings() { }
@Test void cellWithComma_quoted() { }
@Test void cellWithQuote_doubledAndQuoted() { }
@Test void formulaPrefixes_getApostrophe() {
  // targetId "=HYPERLINK(1)" -> '=HYPERLINK(1)
  // "+1", "-1", "@x" likewise
}
@Test void tabAndCrPrefixes_getApostrophe() { }
@Test void formulaPrefix_appliedBeforeQuoting() { }        // "=a,b" -> "'=a,b" wrapped in quotes: "'=a,b"
@Test void plainCell_unchanged() { }
@Test void nullCell_isEmptyField() { }

// backend/api-app/src/test/java/dev/emitkit/api/audit/AUD03AuditQueryIT.java
@Test void csv_returnsEveryMatchingRowAcrossBatches() { }  // 1,200 rows, batch 500 -> 1,200 data lines
@Test void csv_headersAndContentDisposition() { }
@Test void csv_ignoresLimitAndCursor() { }
@Test void csv_appliesFilters_andOtherOrgRowsNeverIncluded() { }
@Test void csv_forbiddenForEditor() { }
@Test void csv_flagOff_returns404() { }
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `AuditCsvWriter` writes one row at a time to a `Writer`. It holds the quoting and formula rules above.
  - In the controller, a `@GetMapping(params = "format=csv", produces = "text/csv")` method returns `ResponseEntity<StreamingResponseBody>`. The JSON method has no `params` condition, so the two mappings do not clash.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(api): audit CSV export with formula-injection guard"`

### Task 3: Contract

- [ ] **Step 1: Write the failing test**

  The existing `OpenApiSnapshotTest` fails once the endpoints exist and the snapshot is stale. That is the failing step.

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :api-app:test --tests '*OpenApiSnapshotTest'`

- [ ] **Step 3: Implement**
  - Run `scripts/export-openapi.sh`. It rewrites `frontend/openapi.json`, and `frontend/src/lib/api/generated/schema.d.ts` is regenerated from it.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "chore(api): export OpenAPI and TS client for audit query"`

---

## Done when

- [ ] All tasks above are committed on `ticket/aud-03`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The generated OpenAPI files are excluded from the count.
- [ ] The feature is off by default behind `AUDIT_LOG` and on when the flag is on.
- [ ] PR description lists what this ticket **Produces** so AUD-04 can start: the query parameters, the `AuditEventView` shape, the cursor format, and the `AUDIT_VIEW` permission.
