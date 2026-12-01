# SRC-04 · Worker: per-source pipeline, output paths, versions, package suffix

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Make the worker run one pipeline per run's spec source: read the source's spec path, write output under `{out}/{slug}/` for every source except `default`, look up versions and snapshots per source, and append `package_suffix` to package names. A `default` run must produce output byte-identical to v1.

**Lane:** WRK · **Depends on:** [SRC-03](SRC-03-scope-endpoints-by-source.md) · **Size budget:** ~700 changed lines (hard limit 1000) · **Branch:** `ticket/src-04`

**Spec:** v2 §3 (output paths, versions, tags) · **Flag:** none. A run only has a non-default source when SRC-02 created one behind `MULTI_SPEC`. The default path is unchanged, and the golden test pins it.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/OutputLayout.java`
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/RunContext.java` (add `SpecSource source`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/pipeline/PipelineRunner.java` (new `SpecSourceRepository` argument on **both** constructors; load the source, pass it to `RunContext`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FetchSpecStep.java` (path from the source; URL sources fail until SRC-07)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/ParseSpecStep.java` (snapshot lookup and save per source)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/DiffSpecStep.java` (last successful run of the source)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/CalcVersionStep.java` (per-source last version and tag prefixes)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (`GeneratorContext` output dir, package names with suffix)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/SyntaxCheckStep.java` (`languagesOf` uses the layout's output dir)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/FinalizeStep.java` (version exists-check and insert per source)
- Modify: the tests that call the changed constructors. `new RunContext(` in `WRK04LintDiffVersionTest`, `WRK05BreakingGateTest`, `WRK07SyntaxCheckTest`, `WRK09CommitOutputTest`, `WRK10FinalizeTest` (pass a source). `new PipelineRunner(` in `WRK01PipelineRunnerTest`, `WRK03FetchParseTest`, `WRK05BreakingGateTest`, `messaging/WRK11RetryCancelIT` (pass a `SpecSourceRepository` stub that returns the project's default source)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/OutputLayoutTest.java`
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/SRC04PerSourcePipelineIT.java`

## Interfaces

- **Consumes:**
  - From SRC-01: `SpecSource` (`getSpecPath()`, `getSlug()`, `getKind()`, `getPackageSuffix()`, `isDefault()`, `tagPrefix(String product)`), `SpecSourceRepository.findById`, `SpecSnapshotRepository.findBySpecSourceIdAndContentHash`, `GenerationRunRepository.findLastSuccessfulNonDryRunBySpecSourceId`, `SdkVersionRepository.findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc` and `existsBySpecSourceIdAndVersion`, and the `setSpecSourceId` setters.
  - From SRC-03: runs and `GenerationJob.specSourceId` are set on creation, so every run row carries a non-null source id.
- **Produces:**
  - `OutputLayout` (package `dev.emitkit.worker.steps`), a `public final` utility class (PUB-04 uses it from `dev.emitkit.worker.publish`):
    - `static String outputDir(String configOutputDir, SpecSource source)`. For `default` it returns `configOutputDir` unchanged. For any other slug it returns `base + slug + "/"`, where `base` is `configOutputDir` with one trailing `/` added when missing. Example: `.emitkit/` and slug `billing` give `.emitkit/billing/`, and the generator writes `.emitkit/billing/sdk/typescript/...`.
  - `RunContext` gains a final constructor argument `SpecSource source`, with accessor `SpecSource source()`.
  - Package names, computed in `RunGeneratorsStep.names(project, config, source)`. Each name is the v1 value. When `source.getPackageSuffix()` is non-null, `-` and the suffix are appended to `npmName`, to `pypiName` when non-null, and to `mavenArtifactId` when non-null. `npmScope` and `mavenGroupId` are not changed.
  - Tag prefixes come from `SpecSource.tagPrefix`. For `default` they are `sdk/v` and `mcp/v`, as in v1.
  - The version history of a source is independent from the other sources. Two sources can release `1.0.0` each.
  - Every run writes exactly one source's output, and its branch name stays `emitkit/run-{runId}`.

## Tasks

### Task 1: OutputLayout and RunContext carries the source

- [ ] **Step 1: Write the failing test** (`OutputLayoutTest`, plain JUnit + AssertJ)

```java
@Test void default_keepsV1Root() {
  assertThat(OutputLayout.outputDir(".emitkit/", defaultSource())).isEqualTo(".emitkit/");
}
@Test void otherSlug_addsSegmentAfterRoot() {
  assertThat(OutputLayout.outputDir(".emitkit/", source("billing"))).isEqualTo(".emitkit/billing/");
}
@Test void rootWithoutTrailingSlash_isNormalised() {
  assertThat(OutputLayout.outputDir("gen", source("billing"))).isEqualTo("gen/billing/");
}
```

`defaultSource()` and `source(slug)` build a `SpecSource` through its public constructor (`projectId` any string, `kind` REPO_FILE, `specPath` "openapi.yaml").

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*OutputLayoutTest'`

- [ ] **Step 3: Implement**
  - `OutputLayout` with the method above.
  - `RunContext`: add the constructor argument and `source()`.
  - `PipelineRunner.run` (where it loads `project` and `config`, before the try block): load `specSources.findById(run.getSpecSourceId())`. A run whose `getSpecSourceId()` is null (in-memory v1 test fixtures; a real row always has it from the V11 trigger) falls back to `specSources.findDefault(run.getProjectId())`. If no source is found, fail the run through the same `markFailed` path with `ErrorCode.SPEC_NOT_FOUND` and "spec source missing". Pass the source to `RunContext`. Add the `SpecSourceRepository` parameter to both `PipelineRunner` constructors (other tickets, e.g. ANL-01, also touch them: keep the new parameter next to `configs`).
  - Update the five test helpers to pass a source. Use the default source built the same way as in `OutputLayoutTest`.

- [ ] **Step 4: Run it — expect PASS**: `cd backend && ./gradlew :worker-app:test --tests '*OutputLayoutTest' --tests '*WRK*'` — the v1 worker tests must still pass with the constructor change.

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): OutputLayout and RunContext carries the spec source"`

### Task 2: Fetch, parse and diff per source

- [ ] **Step 1: Write the failing test** (`SRC04PerSourcePipelineIT`: no shared base class exists, so copy the `@SpringBootTest(classes = WorkerApplication.class ...)` header, properties and fixtures of `WRK12PipelineE2EIT`)

```java
@Test void fetchSpec_readsSourcesOwnPath() {
  // billing source spec_path "specs/billing.yaml"; the repo has both files with different content
  // FETCH_SPEC output commitSha from that file's blob; snapshot content equals billing.yaml
}
@Test void parseSpec_sameContentInTwoSources_storesTwoSnapshots() {
  // identical content hash in default and billing -> two spec_snapshots rows, one per source
}
@Test void diffSpec_comparesAgainstSameSourcesLastRun() {
  // default run SUCCESS on v1 spec; billing run diffs against billing's last run, not default's
}
@Test void urlSource_failsWithNotImplemented_untilSrc07() {
  // kind URL source -> FETCH_SPEC fails with ErrorCode NOT_IMPLEMENTED; no VCS call made
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :worker-app:test --tests '*SRC04*'`

- [ ] **Step 3: Implement**
  - `FetchSpecStep.execute`: `String path = ctx.source().getSpecPath()` for `REPO_FILE`. For `URL`, return `new StepResult.Fail(ErrorCode.NOT_IMPLEMENTED, "URL spec sources are fetched once SRC-07 lands")`. SRC-07 replaces this branch.
  - `ParseSpecStep`: the hash lookup is `snapshots.findBySpecSourceIdAndContentHash(ctx.source().getId(), hash)`. `storeAndPoint` and `save` take the source id, and `fresh.setSpecSourceId(sourceId)` is called before the save. The `DataIntegrityViolationException` retry is unchanged.
  - `DiffSpecStep`: `runs.findLastSuccessfulNonDryRunBySpecSourceId(ctx.source().getId())`.
  - `LintSpecStep` and `RunGeneratorsStep` read the snapshot by the id stored on the run, so they need no change.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): fetch, parse and diff per spec source"`

### Task 3: Output paths, package names, syntax check

- [ ] **Step 1: Write the failing test**

```java
@Test void defaultSource_outputIdenticalToV1() {
  // reuse the WRK12PipelineE2EIT golden fixture: a run on the default source
  // produces the same file list, paths and bytes as the golden tree
}
@Test void secondSource_writesUnderSlug() {
  // billing run -> every generated path starts with ".emitkit/billing/"
  // e.g. ".emitkit/billing/sdk/typescript/package.json"
}
@Test void packageSuffix_appendedToNpmPypiAndMavenNames() {
  // suffix "billing": npmName "api" -> "api-billing"; pypiName "api" -> "api-billing";
  // mavenArtifactId "api" -> "api-billing"; npmScope and maven group unchanged
}
@Test void packageSuffixNull_namesUnchangedFromV1() { }
@Test void syntaxCheck_languagesFoundUnderSlugRoot() {
  // files under ".emitkit/billing/sdk/python/" -> python checked
}
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `RunGeneratorsStep`: `new GeneratorContext(OutputLayout.outputDir(config.getOutputDir(), ctx.source()), run.getSdkVersion(), names(ctx.project(), config, ctx.source()), config.getSdkLanguages(), ai)`. `names` applies the suffix rule from *Produces*.
  - `SyntaxCheckStep` line ~71: `languagesOf(files, OutputLayout.outputDir(ctx.config().getOutputDir(), ctx.source()))`. The `rel.startsWith("sdk/typescript/")` checks then match the path relative to the slugged root, as before.
  - Grep for any other `getOutputDir()` or hard-coded root in `worker-app/src/main` after the change. `PackageArtifactStep`, `CommitOutputStep` and `ManifestBuilder` take their paths from the work-directory entries that `RunGeneratorsStep` writes, so they need no change. If a hard-coded path turns up, route it through `OutputLayout`.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): per-source output paths and package suffix"`

### Task 4: Versions per source

- [ ] **Step 1: Write the failing test**

```java
@Test void calcVersion_usesLastReleaseOfSameSourceOnly() {
  // default released 1.4.0; billing has no release -> billing run does not continue from 1.4.0
}
@Test void calcVersion_highestTagOfSourcePrefixOnly() {
  // repo tags: "sdk/v2.0.0" (default) and "billing/sdk/v3.1.0" (billing)
  // default run continues from 2.0.0; billing run continues from 3.1.0
}
@Test void finalize_sameVersionInTwoSources_bothRecorded() {
  // "1.0.0" recorded for default and for billing -> two sdk_versions rows, no violation
}
@Test void finalize_duplicateInOneSource_isAlreadyReleased() {
  // second "1.0.0" in billing -> existing ALREADY_RELEASED path, no second row
}
```

- [ ] **Step 2: Run it — expect FAIL**

- [ ] **Step 3: Implement**
  - `CalcVersionStep`: `sdkVersions.findFirstBySpecSourceIdOrderByCreatedAtDescIdDesc(ctx.source().getId())`. Replace the static `TAG_PREFIXES` with `List.of(source.tagPrefix("sdk"), source.tagPrefix("mcp"))`, computed inside `highestTaggedVersion(ctx)`. The method becomes non-static or takes the source. `version` and `strategy` logic is unchanged.
  - `FinalizeStep.insertVersion`: `sdkVersions.existsBySpecSourceIdAndVersion(sourceId, version)`. The new `SdkVersion` gets `setSpecSourceId(sourceId)`. Update `WRK10FinalizeTest`'s fake repository, which dispatches on the method name `existsByProjectIdAndVersion`, to the new name.

- [ ] **Step 4: Run it — expect PASS**

- [ ] **Step 5: Commit**: `git commit -m "feat(worker): versions and release tags per spec source"`

---

## Done when

- [ ] All tasks above are committed on `ticket/src-04`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the full v1 suite.
- [ ] `defaultSource_outputIdenticalToV1` passes against the existing golden fixture with no fixture change. A golden diff is a bug in this ticket, not a reason to update the fixture.
- [ ] A URL source run fails with `NOT_IMPLEMENTED` until SRC-07 replaces that branch.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start.
