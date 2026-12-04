# EmitKit v2 — Implementation Plan (index)

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans. **One ticket file = one PR.** Pick any ticket whose dependencies are merged, follow its tasks in order, open the PR.

**Goal:** Deliver EmitKit v2 (Scale & Ecosystem) as 79 small PRs that can be built in parallel, each feature shipping dark behind a feature flag.

**Architecture:** Builds on the shipped v1 modular monolith (`api-app`, `worker-app`, `common`, `domain`, `vcs`, `spec-engine`, `generators/*`, `ai`) and the React SPA in `frontend/`. One early **foundation** ticket (FLAG-01) gives every feature its flag; expand-only migrations (SRC-01) keep v1 behaviour for the `default` spec source, and the contract step (SRC-10) comes last.

**Tech Stack:** as v1, plus bucket4j (Redis), Spring Mail + Thymeleaf, Squid egress proxy, Recharts, Hono (generated mock server), Go 1.23 / .NET 8 / Kotlin 2.x in the toolchain image; Testcontainers Verdaccio + pypiserver, GreenMail, WireMock.

**Spec:** [v2 design](../../specs/2026-10-31-emitkit-rebuild-v2-design.md), on top of [v1](../../specs/2026-10-31-emitkit-rebuild-v1-design.md) and the [overview](../../specs/2026-10-31-emitkit-rebuild-overview-design.md). Refs like `v2 §5.2` / `v1 §5.1` / `ov §5` point there.

**Conventions used in every ticket file** (same as v1)
- Java root package `dev.emitkit`; modules → packages: `common`→`dev.emitkit.common`, `domain`→`dev.emitkit.domain`, `vcs`→`dev.emitkit.vcs`, `spec-engine`→`dev.emitkit.spec`, `generators/*`→`dev.emitkit.gen.*`, `ai`→`dev.emitkit.ai`, `api-app`→`dev.emitkit.api`, `worker-app`→`dev.emitkit.worker`. New generator modules live under `backend/generators/<name>` and are added to `settings.gradle.kts`.
- Backend commands run from `backend/` (`./gradlew :module:test --tests 'Class'`); frontend commands from `frontend/` with Node 22 (`pnpm vitest run path`, `pnpm playwright test`).
- Tests: JUnit 5 + AssertJ; integration tests end in `IT` and use Testcontainers; frontend uses Vitest + Testing Library + MSW.
- Commits: Conventional Commits, one per task (`feat(api): …`, `test(worker): …`).
- **Reading test stubs:** a test shown with only a name (`@Test void revokedToken_returns401() { }`) is pinned by its name plus the ticket's **Interfaces** block — write the assertion the name states, with the values given there. Tests with bodies show the exact values to assert.
- **Contract in the same PR:** a backend ticket that adds or changes REST endpoints exports OpenAPI (`scripts/export-openapi.sh`) and regenerates the TS client in the same PR; WEB tickets depend on that backend ticket.

## Global Constraints

- **PR size:** ≤ 1000 changed lines (added + deleted) per PR, counted by `scripts/pr-size.sh` (lockfiles, `frontend/src/lib/api/generated/**`, `frontend/openapi.json`, `**/src/test/resources/golden/**` and `**/golden-inputs/**` excluded). If a ticket grows past the limit, split it before review, not after.
- One ticket = one PR = one reviewable unit with its own tests. CI must be green, **including the full v1 test suite** (exit criterion 3: no v1 regression).
- **Feature flags:** every user-visible v2 feature checks its flag (see *Flag keys*) on the API (404 when off) and in the UI (hidden when off). With every flag off the product behaves exactly like v1.
- **Migrations:** expand → migrate → contract (exit criterion 4). Each ticket owns the Flyway version reserved for it below; never renumber. FLAG-01 enables `spring.flyway.out-of-order=true` so reserved versions may merge in any order.
- IDs are ULIDs generated in Java; timestamps `timestamptz` UTC; API under `/api/v1`; errors are RFC 9457 Problem Details with a stable `code` (ov §5). New `ErrorCode`s are added by the ticket that first needs them.
- All `*_enc` columns go through `SecretCipher` (Vault Transit, per-row context `{table}:{column}:{rowId}`) — ov §3.1. Secrets are write-only in the API and never logged.
- Audited actions (v2 §4.3) use `@Audited` from AUD-01; tickets that add an audited action depend on AUD-01.
- Frontend: no raw palette classes in feature code; route files ≤ 150 lines; four data states on every data view (ov §4); new shared components go in `frontend/src/ui/` with a story.
- TDD: every ticket lands its tests in the same PR.

## Review Focus

These failure modes are implied by the spec but easy to miss; each has a pinned test in the owning ticket.

1. **v1 users see no change after the multi-spec migration** — the `default` source keeps the v1 output layout, tags and versions → `defaultSource_outputIdenticalToV1` in **SRC-04**, `backfill_createsDefaultSourceAndLinksHistory` in **SRC-01**.
2. **SSRF through spec URLs, including DNS rebinding and redirects** → `dnsRebinding_connectsToFirstResolvedAddress` and `redirectToPrivateRange_blocked` in **SRC-06**.
3. **Secrets leaking** (API tokens, registry credentials, GPG keys, webhook URLs) into logs, responses or audit metadata → `token_neverLogged` in **PUB-04**, `configUpdate_recordsFieldNamesNotValues` in **AUD-01**, `plaintextShownOnlyOnCreate` in **TOK-01**.
4. **Duplicate side effects on redelivery** — outbox relay or RabbitMQ redelivery must not send two emails, create two feed rows, or publish twice → `crashBeforePublish_deliveredOnce` in **NTF-01**, `redeliveredEvent_sentOnce` in **NTF-04**, `duplicateOnMerge_enqueuesOneJobPerTarget` in **PUB-07**.
5. **PR previews never write to the repo and never trust forks** → `previewRun_neverCommitsOrTags` and `secondRun_updatesSameComment` in **PRV-02**, `forkPr_ignored` in **PRV-01**.
6. **Token principals stay inside their org and scopes** → `tokenForOtherOrg_returns404`, `missingScope_returns403` in **TOK-02**.

---

## Flag keys

Defined once in FLAG-01 (`dev.emitkit.common.flags.FeatureFlag`). Ticket → flag: SRC → `MULTI_SPEC` (URL sources also `SPEC_URL`), TOK → `API_TOKENS`, INV → `INVITES`, AUD → `AUDIT_LOG`, NTF-03/04/05/07 → `NOTIFICATIONS`, NTF-06/08 → `IN_APP_FEED`, SCH → `SCHEDULES`, PRV → `PR_PREVIEWS`, Go/C#/Kotlin → `SDK_GO`/`SDK_CSHARP`/`SDK_KOTLIN`, outputs → `OUTPUT_POSTMAN`/`OUTPUT_MOCK`/`OUTPUT_REACT_QUERY`/`OUTPUT_DOCS_SITE`, generated tests → `SDK_TESTS`, overrides → `TEMPLATE_OVERRIDES`, PUB → `DIRECT_PUBLISH`, ANL → `ANALYTICS`, HLT → `OPS_HEALTH`.

`MULTI_SPEC`, `SPEC_URL`, `API_TOKENS`, `INVITES`, `AUDIT_LOG`, `NOTIFICATIONS`, `IN_APP_FEED`, `SCHEDULES`, `PR_PREVIEWS`, `SDK_GO`, `SDK_CSHARP`, `SDK_KOTLIN`, `OUTPUT_POSTMAN`, `OUTPUT_MOCK`, `OUTPUT_REACT_QUERY`, `OUTPUT_DOCS_SITE`, `SDK_TESTS`, `TEMPLATE_OVERRIDES`, `DIRECT_PUBLISH`, `ANALYTICS`, `OPS_HEALTH`

## Migration numbers

v1 ends at `V8`. Reserved versions (out-of-order allowed, see FLAG-01):

| Version | Ticket |
|---|---|
| `V9__feature_flags.sql` | [FLAG-01](FLAG-01-feature-flags.md) |
| `V10__run_model_v2.sql` | [RUN-06](RUN-06-run-model-v2.md) |
| `V11__spec_sources.sql` | [SRC-01](SRC-01-spec-sources-schema.md) |
| `V12__audit_events.sql` | [AUD-01](AUD-01-audit-core.md) |
| `V13__api_tokens.sql` | [TOK-01](TOK-01-api-tokens-backend.md) |
| `V14__outbox.sql` | [NTF-01](NTF-01-outbox-relay.md) |
| `V15__org_invites.sql` | [INV-01](INV-01-invites-backend.md) |
| `V16__notification_channels.sql` | [NTF-03](NTF-03-notification-channels-api.md) |
| `V17__notifications.sql` | [NTF-06](NTF-06-in-app-feed-backend.md) |
| `V18__run_schedules.sql` | [SCH-01](SCH-01-schedules-api.md) |
| `V19__pr_previews_setting.sql` | [PRV-01](PRV-01-pr-preview-trigger.md) |
| `V20__config_v2_fields.sql` | [CFG-01](CFG-01-config-v2-generators.md) |
| `V21__publishing.sql` | [PUB-01](PUB-01-publish-schema-credentials.md) |
| `V22__generation_run_steps.sql` | [ANL-01](ANL-01-run-step-timing.md) |
| `V23__run_daily_stats.sql` | [ANL-02](ANL-02-analytics-rollup-api.md) |
| `V24__platform_admin.sql` | [HLT-01](HLT-01-platform-admin-heartbeat.md) |
| `V25__drop_projects_spec_path.sql` | [SRC-10](SRC-10-drop-projects-spec-path.md) |

---

## Dependency waves

A ticket's wave is the length of its longest dependency chain, computed from the **Depends on** line in each ticket file. A ticket can start as soon as its own dependencies are merged; it doesn't need to wait for the whole previous wave.

| Wave | Tickets |
|---|---|
| 0 | [FLAG-01](FLAG-01-feature-flags.md), [RUN-06](RUN-06-run-model-v2.md), [SRC-01](SRC-01-spec-sources-schema.md), [SRC-06](SRC-06-ssrf-safe-fetcher.md), [AUD-01](AUD-01-audit-core.md), [NTF-01](NTF-01-outbox-relay.md), [GEN-19](GEN-19-toolchain-v2.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md), [PUB-03](PUB-03-publish-sandbox.md), [ANL-01](ANL-01-run-step-timing.md), [ANL-03](ANL-03-chart-card.md), [HLT-01](HLT-01-platform-admin-heartbeat.md) |
| 1 | [SHELL-01](SHELL-01-v2-navigation-shell.md), [SRC-02](SRC-02-spec-sources-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md), [TOK-01](TOK-01-api-tokens-backend.md), [INV-01](INV-01-invites-backend.md), [AUD-02](AUD-02-audit-v1-actions.md), [AUD-03](AUD-03-audit-query-api.md), [NTF-02](NTF-02-emit-v1-events.md), [NTF-03](NTF-03-notification-channels-api.md), [NTF-06](NTF-06-in-app-feed-backend.md), [SCH-01](SCH-01-schedules-api.md), [CFG-01](CFG-01-config-v2-generators.md), [GEN-32](GEN-32-template-readmes-v1.md), [PUB-01](PUB-01-publish-schema-credentials.md), [ANL-02](ANL-02-analytics-rollup-api.md), [HLT-02](HLT-02-health-api.md) |
| 2 | [SRC-04](SRC-04-worker-per-source.md), [SRC-05](SRC-05-webhooks-per-source.md), [SRC-08](SRC-08-web-source-switcher.md), [SRC-09](SRC-09-web-sources-settings.md), [TOK-02](TOK-02-token-auth-filter.md), [TOK-03](TOK-03-web-tokens.md), [INV-03](INV-03-web-invites.md), [AUD-04](AUD-04-web-audit.md), [NTF-04](NTF-04-notification-dispatcher-email.md), [NTF-07](NTF-07-web-notification-settings.md), [NTF-08](NTF-08-web-notification-bell.md), [PRV-01](PRV-01-pr-preview-trigger.md), [CFG-02](CFG-02-web-config-v2.md), [GEN-13](GEN-13-go-sdk-client.md), [GEN-15](GEN-15-csharp-sdk-client.md), [GEN-17](GEN-17-kotlin-sdk-client.md), [GEN-22](GEN-22-postman-generator.md), [GEN-23](GEN-23-mock-server-generator.md), [GEN-24](GEN-24-react-query-generator.md), [GEN-25](GEN-25-docs-site-generator.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-27](GEN-27-sdk-tests-java.md), [PUB-02](PUB-02-publish-targets.md), [PUB-04](PUB-04-publish-worker-npm.md), [ANL-04](ANL-04-web-analytics.md), [HLT-03](HLT-03-dlq-actions.md) |
| 3 | [SRC-07](SRC-07-spec-from-url-pipeline.md), [INV-02](INV-02-invite-email.md), [NTF-05](NTF-05-slack-discord-senders.md), [SCH-03](SCH-03-web-schedule-panel.md), [PRV-02](PRV-02-pr-preview-pipeline.md), [PRV-03](PRV-03-web-pr-previews.md), [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md), [GEN-31](GEN-31-template-overrides-pipeline.md), [PUB-05](PUB-05-publish-pypi.md), [PUB-06](PUB-06-publish-maven-central.md), [PUB-07](PUB-07-publish-triggers.md), [PUB-08](PUB-08-web-publishing-settings.md), [HLT-04](HLT-04-web-admin-health.md) |
| 4 | [SRC-10](SRC-10-drop-projects-spec-path.md), [SCH-02](SCH-02-scheduler.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-33](GEN-33-template-overrides-list.md), [PUB-09](PUB-09-web-versions-publish.md), [E2E-02](E2E-02-e2e-team-ops.md) |
| 5 | [GEN-28](GEN-28-sdk-tests-go-cs-kt.md), [E2E-01](E2E-01-e2e-sources-runs-publishing.md) |

**Lanes:** `PLAT` platform · `CORE` shared backend · `API` api-app features · `WRK` worker · `GEN` generators · `SBX` sandbox & toolchain · `UI` design system · `WEB` frontend pages & E2E.

**Milestones (v2 §12) → tickets:** 1 multi-spec & URL: SRC-01…10 · 2 team: TOK, INV, AUD · 3 notifications: NTF · 4 schedules & previews: RUN-06, SCH, PRV · 5 languages: CFG-01/02, GEN-13…20 · 6 other outputs: GEN-21…29 · 7 overrides: GEN-30…32 · 8 publishing: PUB · 9 analytics & ops: ANL, HLT. Foundation: FLAG-01, SHELL-01. Exit: E2E-01/02.

## Merge notes

- **SRC-10 ships as two PRs.** Part A (`ticket/src-10`) is code only and stops reading/writing `projects.spec_path`. Part B (`ticket/src-10-drop`) is `V25`, which drops the column, the four sync triggers and both functions. Part B merges **last in v2**, after every API and worker replica runs Part A. Tickets that merge after Part B set `spec_source_id` in their test fixtures.
- **Shared hotspots.** These files are edited by several tickets. Each ticket keeps its change additive (append a constructor argument, list entry, map entry or test row), and whichever PR merges second rebases and resolves:
  - `PipelineRunner` constructors: SRC-04, ANL-01, PRV-02. `RunService`: SRC-03, SRC-05, SCH-02, PRV-01. `ProjectDetail`: NTF-03, PRV-01, SRC-10.
  - `GeneratorContext`: CFG-01 adds `options`, GEN-30 adds `templateOverrides`, in either merge order; the final component order is `…, ai, options, templateOverrides`. `GeneratorRegistry` default list: GEN-13, 15, 17, 20, 22, 23, 24.
  - `FlagOrgResolver.ORG_QUERIES`: every ticket that adds a flag-gated route keyed by a non-org path variable adds one `Map.entry` line (SQL plus the not-found detail its own controller throws). `RolePermissionsTest`: AUD-03, PUB-01. The pinned error-code count in `frontend/src/lib/api/client.test.ts`: INV-01, SRC-06, GEN-30. `ProjectLayout.tsx` and `queryKeys.ts`: SRC-08, SRC-09.
  - Independent tickets that meet in one place: whichever of PUB-04 and HLT-03 merges second adds the `publish.dlq → (emitkit.publish, publish)` entry to `DlqService.ROUTES`; whichever of SRC-07 and ANL-01 merges second makes SRC-07's no-change `StepResult.Done` path record its step through `StepTimings`.
- **Flag tests** use FLAG-01's `@Import(FlagTestSupport.class)` and `FlagSwitch` (`set`, `allowOrgs`, `resetAll`); no ticket declares its own `@Primary FeatureFlags`.
- **Spec deviation (HLT-02/03).** Queue depth and DLQ peek use AMQP (`queueDeclarePassive`, a private channel) instead of the RabbitMQ management HTTP API named in v2 §8, because the prod RabbitMQ image has no management plugin.
- **Known limitation (AUD-01).** Audit rows are append-only through database triggers that block UPDATE, DELETE and TRUNCATE for every role. A separate non-owner database role for the app is a follow-up ops ticket outside v2.

---

## Tickets

| Ticket | Title | Lane | Depends on | Size | Wave |
|---|---|---|---|---|---|
| [FLAG-01](FLAG-01-feature-flags.md) | Feature flag service | PLAT | — | 650 | 0 |
| [RUN-06](RUN-06-run-model-v2.md) | Run model v2 + VcsClient comments, statuses, PR files | API | — | 650 | 0 |
| [SRC-01](SRC-01-spec-sources-schema.md) | Migration: spec_sources + backfill | CORE | — | 600 | 0 |
| [SRC-06](SRC-06-ssrf-safe-fetcher.md) | SSRF-safe HTTP fetcher | CORE | — | 550 | 0 |
| [AUD-01](AUD-01-audit-core.md) | Audit log core: table, @Audited aspect, retention | CORE | — | 700 | 0 |
| [NTF-01](NTF-01-outbox-relay.md) | Outbox + relay to emitkit.events | CORE | — | 750 | 0 |
| [GEN-19](GEN-19-toolchain-v2.md) | Toolchain image v2: Go, .NET, Kotlin | SBX | — | 550 | 0 |
| [GEN-21](GEN-21-example-synthesizer.md) | Deterministic example synthesizer | GEN | — | 550 | 0 |
| [GEN-30](GEN-30-template-resolver.md) | Template overrides core: resolver, limits, contract version | GEN | — | 550 | 0 |
| [PUB-03](PUB-03-publish-sandbox.md) | Egress-restricted publish sandbox | SBX | — | 650 | 0 |
| [ANL-01](ANL-01-run-step-timing.md) | Per-step timing table | WRK | — | 400 | 0 |
| [ANL-03](ANL-03-chart-card.md) | Charts foundation: Recharts + ChartCard | UI | — | 550 | 0 |
| [HLT-01](HLT-01-platform-admin-heartbeat.md) | Platform admin flag + worker heartbeats | CORE | — | 500 | 0 |
| [SHELL-01](SHELL-01-v2-navigation-shell.md) | v2 navigation: org Settings sub-pages, sidebar entries, top-bar slot | WEB | [FLAG-01](FLAG-01-feature-flags.md) | 450 | 1 |
| [SRC-02](SRC-02-spec-sources-api.md) | Spec-source CRUD API | API | [SRC-01](SRC-01-spec-sources-schema.md), [FLAG-01](FLAG-01-feature-flags.md) | 700 | 1 |
| [SRC-03](SRC-03-scope-endpoints-by-source.md) | Scope spec, lint, diff, runs and versions endpoints by source | API | [SRC-01](SRC-01-spec-sources-schema.md) | 800 | 1 |
| [TOK-01](TOK-01-api-tokens-backend.md) | API tokens: schema, service, admin endpoints | API | [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md) | 650 | 1 |
| [INV-01](INV-01-invites-backend.md) | Invites + member removal backend | API | [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md), [NTF-01](NTF-01-outbox-relay.md) | 800 | 1 |
| [AUD-02](AUD-02-audit-v1-actions.md) | Audit the v1 actions | API | [AUD-01](AUD-01-audit-core.md) | 600 | 1 |
| [AUD-03](AUD-03-audit-query-api.md) | Audit query API + CSV export | API | [AUD-01](AUD-01-audit-core.md), [FLAG-01](FLAG-01-feature-flags.md) | 550 | 1 |
| [NTF-02](NTF-02-emit-v1-events.md) | Emit domain events from the v1 flow | WRK | [NTF-01](NTF-01-outbox-relay.md), [RUN-06](RUN-06-run-model-v2.md) | 450 | 1 |
| [NTF-03](NTF-03-notification-channels-api.md) | Notification channels, rules and mutes API | API | [NTF-01](NTF-01-outbox-relay.md), [AUD-01](AUD-01-audit-core.md), [FLAG-01](FLAG-01-feature-flags.md) | 750 | 1 |
| [NTF-06](NTF-06-in-app-feed-backend.md) | In-app notification feed backend | API | [NTF-01](NTF-01-outbox-relay.md), [FLAG-01](FLAG-01-feature-flags.md) | 800 | 1 |
| [SCH-01](SCH-01-schedules-api.md) | Run schedules: schema + API | API | [SRC-01](SRC-01-spec-sources-schema.md), [FLAG-01](FLAG-01-feature-flags.md) | 600 | 1 |
| [CFG-01](CFG-01-config-v2-generators.md) | Config: v2 outputs, languages and fields | API | [FLAG-01](FLAG-01-feature-flags.md) | 650 | 1 |
| [GEN-32](GEN-32-template-readmes-v1.md) | Template READMEs for the v1 generators | GEN | [GEN-30](GEN-30-template-resolver.md) | 700 | 1 |
| [PUB-01](PUB-01-publish-schema-credentials.md) | Publishing schema + registry credentials API | API | [FLAG-01](FLAG-01-feature-flags.md), [AUD-01](AUD-01-audit-core.md), [SRC-01](SRC-01-spec-sources-schema.md) | 700 | 1 |
| [ANL-02](ANL-02-analytics-rollup-api.md) | Analytics rollup + API | API | [ANL-01](ANL-01-run-step-timing.md), [FLAG-01](FLAG-01-feature-flags.md) | 800 | 1 |
| [HLT-02](HLT-02-health-api.md) | Queue & worker health API | API | [HLT-01](HLT-01-platform-admin-heartbeat.md), [FLAG-01](FLAG-01-feature-flags.md) | 650 | 1 |
| [SRC-04](SRC-04-worker-per-source.md) | Worker: per-source pipeline, output paths, versions, package suffix | WRK | [SRC-03](SRC-03-scope-endpoints-by-source.md) | 700 | 2 |
| [SRC-05](SRC-05-webhooks-per-source.md) | Webhooks per source: push fan-out and slugged tags | API | [SRC-03](SRC-03-scope-endpoints-by-source.md) | 450 | 2 |
| [SRC-08](SRC-08-web-source-switcher.md) | Web: spec source switcher | WEB | [SRC-02](SRC-02-spec-sources-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md) | 650 | 2 |
| [SRC-09](SRC-09-web-sources-settings.md) | Web: spec sources settings page | WEB | [SRC-02](SRC-02-spec-sources-api.md) | 700 | 2 |
| [TOK-02](TOK-02-token-auth-filter.md) | Bearer token auth + rate limit | API | [TOK-01](TOK-01-api-tokens-backend.md) | 650 | 2 |
| [TOK-03](TOK-03-web-tokens.md) | Web: API tokens page | WEB | [TOK-01](TOK-01-api-tokens-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 550 | 2 |
| [INV-03](INV-03-web-invites.md) | Web: invites, accept page, member removal | WEB | [INV-01](INV-01-invites-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 750 | 2 |
| [AUD-04](AUD-04-web-audit.md) | Web: audit log page | WEB | [AUD-03](AUD-03-audit-query-api.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 750 | 2 |
| [NTF-04](NTF-04-notification-dispatcher-email.md) | notification-dispatcher + email sender | WRK | [NTF-03](NTF-03-notification-channels-api.md) | 850 | 2 |
| [NTF-07](NTF-07-web-notification-settings.md) | Web: notification channels, rules and mutes | WEB | [NTF-03](NTF-03-notification-channels-api.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 800 | 2 |
| [NTF-08](NTF-08-web-notification-bell.md) | Web: notification bell | WEB | [NTF-06](NTF-06-in-app-feed-backend.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 500 | 2 |
| [PRV-01](PRV-01-pr-preview-trigger.md) | PR preview trigger | API | [RUN-06](RUN-06-run-model-v2.md), [SRC-03](SRC-03-scope-endpoints-by-source.md), [FLAG-01](FLAG-01-feature-flags.md) | 600 | 2 |
| [CFG-02](CFG-02-web-config-v2.md) | Web: config form for v2 outputs and languages | WEB | [CFG-01](CFG-01-config-v2-generators.md) | 600 | 2 |
| [GEN-13](GEN-13-go-sdk-client.md) | Go SDK: module, client, errors | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) | 650 | 2 |
| [GEN-15](GEN-15-csharp-sdk-client.md) | C# SDK: project, client, exceptions | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) | 650 | 2 |
| [GEN-17](GEN-17-kotlin-sdk-client.md) | Kotlin SDK: build, client, errors | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) | 650 | 2 |
| [GEN-22](GEN-22-postman-generator.md) | Postman collection generator | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md) | 650 | 2 |
| [GEN-23](GEN-23-mock-server-generator.md) | Mock server generator (Hono) | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-21](GEN-21-example-synthesizer.md), [GEN-30](GEN-30-template-resolver.md), [GEN-19](GEN-19-toolchain-v2.md) | 850 | 2 |
| [GEN-24](GEN-24-react-query-generator.md) | React Query hooks generator | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) | 650 | 2 |
| [GEN-25](GEN-25-docs-site-generator.md) | Docs site generator + GitHub Pages workflow | GEN | [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md), [GEN-21](GEN-21-example-synthesizer.md) | 600 | 2 |
| [GEN-26](GEN-26-sdk-tests-ts-py.md) | Generated SDK tests: TypeScript + Python | GEN | [CFG-01](CFG-01-config-v2-generators.md) | 750 | 2 |
| [GEN-27](GEN-27-sdk-tests-java.md) | Generated SDK tests: Java | GEN | [CFG-01](CFG-01-config-v2-generators.md) | 500 | 2 |
| [PUB-02](PUB-02-publish-targets.md) | Publish targets API + workflow mutual exclusion | API | [PUB-01](PUB-01-publish-schema-credentials.md), [SRC-01](SRC-01-spec-sources-schema.md), [CFG-01](CFG-01-config-v2-generators.md) | 550 | 2 |
| [PUB-04](PUB-04-publish-worker-npm.md) | Publish worker + npm publisher | WRK | [PUB-01](PUB-01-publish-schema-credentials.md), [PUB-03](PUB-03-publish-sandbox.md) | 850 | 2 |
| [ANL-04](ANL-04-web-analytics.md) | Web: analytics dashboard | WEB | [ANL-02](ANL-02-analytics-rollup-api.md), [ANL-03](ANL-03-chart-card.md), [SHELL-01](SHELL-01-v2-navigation-shell.md) | 750 | 2 |
| [HLT-03](HLT-03-dlq-actions.md) | DLQ actions: list, requeue, discard | API | [HLT-02](HLT-02-health-api.md), [AUD-01](AUD-01-audit-core.md) | 500 | 2 |
| [SRC-07](SRC-07-spec-from-url-pipeline.md) | Spec from URL in the pipeline + no-change short-circuit | WRK | [SRC-04](SRC-04-worker-per-source.md), [SRC-06](SRC-06-ssrf-safe-fetcher.md) | 550 | 3 |
| [INV-02](INV-02-invite-email.md) | Invite email delivery | API | [INV-01](INV-01-invites-backend.md), [NTF-04](NTF-04-notification-dispatcher-email.md) | 300 | 3 |
| [NTF-05](NTF-05-slack-discord-senders.md) | Slack and Discord senders | WRK | [NTF-04](NTF-04-notification-dispatcher-email.md) | 450 | 3 |
| [SCH-03](SCH-03-web-schedule-panel.md) | Web: Schedule panel + CronBuilder | WEB | [SCH-01](SCH-01-schedules-api.md), [SRC-08](SRC-08-web-source-switcher.md) | 700 | 3 |
| [PRV-02](PRV-02-pr-preview-pipeline.md) | Worker: preview mode, PR comment, commit status | WRK | [RUN-06](RUN-06-run-model-v2.md), [SRC-04](SRC-04-worker-per-source.md) | 900 | 3 |
| [PRV-03](PRV-03-web-pr-previews.md) | Web: PR previews setting + preview runs | WEB | [PRV-01](PRV-01-pr-preview-trigger.md) | 350 | 3 |
| [GEN-14](GEN-14-go-sdk-models.md) | Go SDK: models + services | GEN | [GEN-13](GEN-13-go-sdk-client.md) | 750 | 3 |
| [GEN-16](GEN-16-csharp-sdk-models.md) | C# SDK: models + resources | GEN | [GEN-15](GEN-15-csharp-sdk-client.md) | 750 | 3 |
| [GEN-18](GEN-18-kotlin-sdk-models.md) | Kotlin SDK: models + resources | GEN | [GEN-17](GEN-17-kotlin-sdk-client.md) | 750 | 3 |
| [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) | Sandbox runs generated SDK tests | SBX | [GEN-19](GEN-19-toolchain-v2.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-27](GEN-27-sdk-tests-java.md) | 650 | 3 |
| [GEN-31](GEN-31-template-overrides-pipeline.md) | Template overrides in the pipeline + v1 generators read overrides | WRK | [GEN-30](GEN-30-template-resolver.md), [SRC-04](SRC-04-worker-per-source.md), [FLAG-01](FLAG-01-feature-flags.md) | 650 | 3 |
| [PUB-05](PUB-05-publish-pypi.md) | PyPI publisher | WRK | [PUB-04](PUB-04-publish-worker-npm.md) | 400 | 3 |
| [PUB-06](PUB-06-publish-maven-central.md) | Maven Central publisher (Java + Kotlin) | WRK | [PUB-04](PUB-04-publish-worker-npm.md) | 650 | 3 |
| [PUB-07](PUB-07-publish-triggers.md) | Publish triggers: on merge + manual + job status | API | [PUB-02](PUB-02-publish-targets.md), [SRC-05](SRC-05-webhooks-per-source.md), [NTF-01](NTF-01-outbox-relay.md), [PUB-04](PUB-04-publish-worker-npm.md) | 550 | 3 |
| [PUB-08](PUB-08-web-publishing-settings.md) | Web: registry credentials + publishing settings | WEB | [PUB-02](PUB-02-publish-targets.md), [SHELL-01](SHELL-01-v2-navigation-shell.md), [SRC-09](SRC-09-web-sources-settings.md) | 750 | 3 |
| [HLT-04](HLT-04-web-admin-health.md) | Web: admin health page | WEB | [HLT-02](HLT-02-health-api.md), [HLT-03](HLT-03-dlq-actions.md) | 650 | 3 |
| [SRC-10](SRC-10-drop-projects-spec-path.md) | Contract step: drop projects.spec_path | CORE | [SRC-04](SRC-04-worker-per-source.md), [SRC-05](SRC-05-webhooks-per-source.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [PRV-01](PRV-01-pr-preview-trigger.md), [SRC-09](SRC-09-web-sources-settings.md) | 300 | 4 |
| [SCH-02](SCH-02-scheduler.md) | Scheduler: fire due schedules | API | [SCH-01](SCH-01-schedules-api.md), [SRC-03](SRC-03-scope-endpoints-by-source.md), [RUN-06](RUN-06-run-model-v2.md), [SRC-07](SRC-07-spec-from-url-pipeline.md) | 500 | 4 |
| [GEN-20](GEN-20-compile-tests-v2.md) | Compile tests for Go, C#, Kotlin | GEN | [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-19](GEN-19-toolchain-v2.md) | 300 | 4 |
| [GEN-33](GEN-33-template-overrides-list.md) | Template overrides: API + Config tab list | WEB | [GEN-31](GEN-31-template-overrides-pipeline.md) | 400 | 4 |
| [PUB-09](PUB-09-web-versions-publish.md) | Web: publish from Versions | WEB | [PUB-07](PUB-07-publish-triggers.md) | 450 | 4 |
| [E2E-02](E2E-02-e2e-team-ops.md) | E2E: tokens, invites, audit, notifications, analytics, health | WEB | [TOK-02](TOK-02-token-auth-filter.md), [TOK-03](TOK-03-web-tokens.md), [INV-02](INV-02-invite-email.md), [INV-03](INV-03-web-invites.md), [AUD-02](AUD-02-audit-v1-actions.md), [AUD-04](AUD-04-web-audit.md), [NTF-02](NTF-02-emit-v1-events.md), [NTF-05](NTF-05-slack-discord-senders.md), [NTF-07](NTF-07-web-notification-settings.md), [NTF-08](NTF-08-web-notification-bell.md), [ANL-04](ANL-04-web-analytics.md), [HLT-04](HLT-04-web-admin-health.md) | 800 | 4 |
| [GEN-28](GEN-28-sdk-tests-go-cs-kt.md) | Generated SDK tests: Go, C#, Kotlin | GEN | [GEN-14](GEN-14-go-sdk-models.md), [GEN-16](GEN-16-csharp-sdk-models.md), [GEN-18](GEN-18-kotlin-sdk-models.md), [GEN-26](GEN-26-sdk-tests-ts-py.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md) | 850 | 5 |
| [E2E-01](E2E-01-e2e-sources-runs-publishing.md) | E2E: sources, schedules, previews, publishing | WEB | [SRC-09](SRC-09-web-sources-settings.md), [SRC-07](SRC-07-spec-from-url-pipeline.md), [SCH-02](SCH-02-scheduler.md), [SCH-03](SCH-03-web-schedule-panel.md), [PRV-02](PRV-02-pr-preview-pipeline.md), [PRV-03](PRV-03-web-pr-previews.md), [PUB-05](PUB-05-publish-pypi.md), [PUB-06](PUB-06-publish-maven-central.md), [PUB-09](PUB-09-web-versions-publish.md), [GEN-20](GEN-20-compile-tests-v2.md), [GEN-29](GEN-29-sandbox-runs-sdk-tests.md), [GEN-31](GEN-31-template-overrides-pipeline.md), [GEN-33](GEN-33-template-overrides-list.md), [CFG-02](CFG-02-web-config-v2.md), [GEN-22](GEN-22-postman-generator.md), [GEN-23](GEN-23-mock-server-generator.md), [GEN-24](GEN-24-react-query-generator.md), [GEN-25](GEN-25-docs-site-generator.md) | 800 | 5 |
