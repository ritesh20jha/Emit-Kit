# GEN-30 · Template overrides core: resolver, limits, contract version

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Add the template override resolver to `generators/core`: an override in `.emitkit/templates/{generator}/{template}.mustache` wins over the built-in template, rendering is limited in time and output size, outdated override contracts produce a lint warning, and the README format for `templates/{generator}/README.md` is fixed for every generator ticket.

**Lane:** GEN · **Depends on:** — · **Size budget:** ~550 changed lines (hard limit 1000) · **Branch:** `ticket/gen-30`

**Spec:** v2 §6.3 · **Flag:** none (internal generator API; nothing user-visible until [GEN-31](GEN-31-template-overrides-pipeline.md) wires it behind `TEMPLATE_OVERRIDES`)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/core/src/main/java/dev/emitkit/gen/core/TemplateOverrides.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/Templates.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorContext.java`
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/Generator.java` (SPI gains default methods `templateName()` and `templateContractVersion()`)
- Modify: `backend/generators/typescript-sdk/src/main/java/dev/emitkit/gen/typescriptsdk/TypeScriptSdkGenerator.java` (overrides `templateName()` to `typescript-sdk`; its id `TS_SDK` would derive `ts-sdk`)
- Modify: `backend/generators/python-sdk/src/main/java/dev/emitkit/gen/pythonsdk/PythonSdkGenerator.java` (overrides `templateName()` to `python-sdk`; `PY_SDK` would derive `py-sdk`)
- Modify: `backend/common/src/main/java/dev/emitkit/common/error/ErrorCode.java` (adds `TEMPLATE_LIMIT`)
- Modify: `backend/worker-app/src/main/java/dev/emitkit/worker/steps/RunGeneratorsStep.java` (passes a `TEMPLATE_LIMIT` failure through unwrapped)
- Create: `backend/generators/core/src/testFixtures/java/dev/emitkit/gen/core/templates/TemplateReadme.java` (README format checker used by every generator test; see Task 4)
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/TemplateOverridesTest.java`
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/TemplatesOverrideTest.java`
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/GeneratorContextTest.java`
- Test: `backend/generators/core/src/test/java/dev/emitkit/gen/core/templates/TemplateReadmeTest.java`
- Test: `backend/generators/core/src/test/resources/templates/dummy/bye.mustache` (content `Bye {{name}}`, newline at end)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/WRK01PipelineRunnerTest.java` (add one case to the existing `@Nested WRK06RunGenerators` group)
- Test: `backend/worker-app/src/test/java/dev/emitkit/worker/steps/GeneratorSpiTest.java`

## Interfaces

- **Consumes:** `Templates`, `GeneratorContext`, `Generator` (v1, `generators/core`); `LintIssue` and `Severity` (`dev.emitkit.spec.lint`, spec-engine); `AppException` and `ErrorCode` (`common`); `RunGeneratorsStep` (worker-app). The brief's name `LintFinding` does not exist in the codebase, so this ticket reuses `LintIssue`, the record the spec linter already returns.
- **Produces:** the API below. Generator tickets code against these names exactly.

```java
// package dev.emitkit.gen.core

// Templates.java (existing class; two methods are new)
public static Templates forGenerator(String name);                        // unchanged: no overrides
public static Templates forGenerator(String name, TemplateOverrides overrides); // NEW
public String render(String template, Object context);                    // override first, then built-in
// package-private, for tests only:
static Templates limited(String name, TemplateOverrides overrides, Duration timeout, int maxOutputBytes);

// TemplateOverrides.java (NEW)
public record TemplateOverrides(List<TemplateOverride> entries) {
  public static final TemplateOverrides NONE;                             // entries() is empty
  public static final String ROOT = ".emitkit/templates/";
  public static final String OUTDATED_RULE = "template-contract-outdated";
  // Keys are repo paths of the form .emitkit/templates/{generator}/{template}.mustache, where
  // {template} may contain one or more "/" segments (the docs generator renders "examples/curl",
  // so its override path is .emitkit/templates/docs/examples/curl.mustache). Segments must start
  // with a letter or digit, so "..", "." and empty segments are rejected.
  // Throws IllegalArgumentException for any other path.
  public static TemplateOverrides fromRepoFiles(Map<String, String> contentByRepoPath);
  // True when the path would be accepted by fromRepoFiles. GEN-31's FETCH_SPEC filters with it.
  public static boolean isOverridePath(String repoPath);
  public Optional<String> sourceOf(String generator, String template);
  // One WARNING per override whose contract is missing or lower than currentContractVersion.
  public List<LintIssue> contractFindings(String generator, int currentContractVersion);

  public record TemplateOverride(
      String generator,
      String template,              // path below the generator folder without ".mustache", e.g. "client.ts" or "examples/curl"
      String path,                  // repo path, e.g. ".emitkit/templates/typescript-sdk/client.ts.mustache"
      String source,                // full file content
      @Nullable Integer contractVersion,   // N from {{! emitkit-contract: N }}, null if absent
      @Nullable Integer contractLine) {}   // 1-based line of that comment, null if absent
}

// GeneratorContext.java (record gains one component: templateOverrides)
// Final v2 shape after both GEN-30 and CFG-01 have merged (canonical constructor order):
//   GeneratorContext(String outputDir, String version, PackageNames names, List<String> sdkLanguages,
//                    Optional<DocsAiAssistant> ai, GeneratorOptions options, TemplateOverrides templateOverrides)
// GEN-30 is wave 0 and CFG-01 wave 1, so this ticket merges first: the record is
//   (outputDir, version, names, sdkLanguages, ai, templateOverrides)
// and CFG-01 then inserts `options` (GeneratorOptions: docsSiteBasePath, generateTests; PUB-02 later
// adds directPublishGenerators) between `ai` and `templateOverrides`, updating the copy in
// withTemplateOverrides. If CFG-01 happens to merge first, insert templateOverrides after options.
// Callers never depend on the order because they use only these two forms:
public GeneratorContext(String outputDir, String version, PackageNames names,
    List<String> sdkLanguages, Optional<DocsAiAssistant> ai);          // kept; defaults for new parts
public GeneratorContext withTemplateOverrides(TemplateOverrides overrides); // NEW, returns a copy
// (CFG-01 adds the matching withOptions(GeneratorOptions).) Every new call site in v2 tickets
// (RunGeneratorsStep in GEN-31, generator tests) writes
//   new GeneratorContext(out, version, names, langs, ai).withTemplateOverrides(o)
// and never calls the canonical constructor directly.
// Generators read generate_tests from ctx.options().generateTests(); this ticket does not touch it.

// common: dev.emitkit.common.error.ErrorCode
TEMPLATE_LIMIT(422)   // a template exceeded its render time or output size

// Generator.java (SPI gains two default methods; no generator has to override them)
public interface Generator {
  GeneratorId id();
  List<GeneratedFile> generate(ApiModel model, GeneratorContext ctx);
  /**
   * The folder name under templates/ and under .emitkit/templates/. Default: the id in lower case
   * with '_' replaced by '-' (CSHARP_SDK → "csharp-sdk"). TS_SDK and PY_SDK override it.
   */
  default String templateName() { return id().name().toLowerCase(Locale.ROOT).replace('_', '-'); }
  /** The contract version the built-in templates implement. Default 1. */
  default int templateContractVersion() { return 1; }
}

// No per-class constant is needed. A generator overrides templateContractVersion() only when
// its templates change incompatibly.
```

**Override contract marker.** The first line of an override that declares its contract is `{{! emitkit-contract: N }}`. Mustache renders a comment line to nothing, so the marker never reaches output. Regex used for parsing: `\{\{!\s*emitkit-contract:\s*(\d+)\s*\}\}`.

**Limits and errors.**
- Render time: 5 s per template (virtual thread, timed wait). On timeout the render is cancelled and `AppException(TEMPLATE_LIMIT, "template {generator}/{template} did not finish within 5 s")` is thrown.
- Output: more than 10 MiB (10 × 1024 × 1024 UTF-8 bytes) throws `AppException(TEMPLATE_LIMIT, "template {generator}/{template} output exceeds 10 MB")`.
- Missing template: `IllegalArgumentException` with the path in the message (unchanged).
- Missing variable or section, or a parse error: the `MustacheException` propagates unchanged (unchanged v1 behaviour).
- Compile and render both use the existing `Mustache.compiler().escapeHTML(false).strictSections(true)`.

**Generator run path.** `RunGeneratorsStep.resultOf` rethrows an `AppException` whose code is `TEMPLATE_LIMIT` as is. Every other generator failure is still wrapped as `GENERATOR_ERROR`. The run therefore fails with code `TEMPLATE_LIMIT`.

### README format for `templates/{generator}/README.md`

The file is a plain Markdown file on the classpath at `backend/generators/{module}/src/main/resources/templates/{generator}/README.md`. It has no `.mustache` suffix, so `Templates` never renders it. Every generator's README must follow this layout exactly:

```
# {generator} templates

Template contract version: N

<one paragraph: what the generator emits and where>

## Templates

| Template | Output |
|---|---|
| `client.ts` | `src/client.ts` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | API title from the spec |
| `resources` | list | one item per tag; inside it `name` is the tag name |
```

Rules:
1. The line `Template contract version: N` appears once, with N a plain integer equal to the generator's `templateContractVersion()`.
2. The `## Context variables` table has one row per name. The first cell is the name in backticks. Loop-local names (for example `name` inside `resources`) are documented as their own rows, and the description says where they apply.
3. Every tag name used in the generator's built-in templates (`{{x}}`, `{{#x}}`, `{{^x}}`, excluding `.`, comments `{{!`, partials `{{>` and `{{/x}}` closers) must appear as a row. GEN-32 enforces this with `TemplateReadme`.

## Tasks

### Task 1: Parse overrides and contract findings

- [ ] **Step 1: Write the failing test**

```java
class TemplateOverridesTest {
  @Test void parsesGeneratorAndTemplateFromPath() {
    var o = TemplateOverrides.fromRepoFiles(Map.of(
        ".emitkit/templates/typescript-sdk/client.ts.mustache",
        "{{! emitkit-contract: 2 }}\nx\n"));
    assertThat(o.entries()).singleElement().satisfies(e -> {
      assertThat(e.generator()).isEqualTo("typescript-sdk");
      assertThat(e.template()).isEqualTo("client.ts");
      assertThat(e.contractVersion()).isEqualTo(2);
      assertThat(e.contractLine()).isEqualTo(1);
    });
  }
  @Test void noMarker_hasNullVersionAndLine() { /* source "x\n" → both null */ }
  @Test void acceptsNestedTemplateName() {
    var o = TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/docs/examples/curl.mustache", "x"));
    assertThat(o.entries()).singleElement().satisfies(e -> {
      assertThat(e.generator()).isEqualTo("docs");
      assertThat(e.template()).isEqualTo("examples/curl");
    });
    assertThat(o.sourceOf("docs", "examples/curl")).contains("x");
  }
  @Test void rejectsTraversalAndEmptySegments() {
    // ".emitkit/templates/docs/../x.mustache", ".emitkit/templates/docs/./x.mustache",
    // ".emitkit/templates/docs//x.mustache", ".emitkit/templates/x.mustache" → IAE each
  }
  @Test void rejectsOtherRootsAndExtensions() { /* ".emitkit/other/x.mustache", "templates/x/y.mustache", ".emitkit/templates/x/y.md" → IAE each */ }
  @Test void isOverridePath_matchesWhatFromRepoFilesAccepts() {
    // true: ".emitkit/templates/typescript-sdk/client.ts.mustache", ".emitkit/templates/docs/examples/curl.mustache"
    // false: ".emitkit/templates/README.md", ".emitkit/templates/x/y.md", "x/.emitkit/templates/a/b.mustache"
  }
  @Test void noneHasNoEntries() { assertThat(TemplateOverrides.NONE.entries()).isEmpty(); }
  @Test void olderContract_isWarning() {
    var o = TemplateOverrides.fromRepoFiles(Map.of(
        ".emitkit/templates/typescript-sdk/client.ts.mustache", "{{! emitkit-contract: 2 }}\n"));
    assertThat(o.contractFindings("typescript-sdk", 3)).singleElement().satisfies(f -> {
      assertThat(f.ruleId()).isEqualTo("template-contract-outdated");
      assertThat(f.severity()).isEqualTo(Severity.WARNING);
      assertThat(f.jsonPath()).isEqualTo(".emitkit/templates/typescript-sdk/client.ts.mustache");
      assertThat(f.line()).isEqualTo(1);
    });
  }
  @Test void sameOrNewerContract_noFinding() { /* declared 3 vs current 3 → empty; declared 4 vs 3 → empty */ }
  @Test void missingMarker_isWarningWithNullLine() { /* message contains "declares no emitkit-contract version", line null */ }
  @Test void findingsOnlyForThatGenerator() { /* typescript-sdk override, contractFindings("python-sdk", 3) → empty */ }
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.TemplateOverridesTest'`

- [ ] **Step 3: Implement** `TemplateOverrides.java`.
  - `fromRepoFiles` checks each key with `^\.emitkit/templates/([a-z0-9][a-z0-9-]*)/((?:[A-Za-z0-9][A-Za-z0-9._-]*/)*[A-Za-z0-9][A-Za-z0-9._-]*)\.mustache$`. Group 2 is the template name; the v1 docs generator's `examples/curl` is the only nested name today. Any other key throws `IllegalArgumentException` naming the path.
  - `isOverridePath` applies the same regex; `fromRepoFiles` calls it, so the two cannot drift.
  - Parse the marker with the regex above, per line, and keep the first match's number and 1-based line.
  - `entries` is sorted by path and copied with `List.copyOf`. The record's compact constructor does this.
  - `contractFindings` builds one `LintIssue(OUTDATED_RULE, Severity.WARNING, path, contractLine, message)` for each entry of that generator whose `contractVersion` is null or below `currentContractVersion`. Messages:
    - `"template declares contract N but generator G is at contract M"`
    - `"template declares no emitkit-contract version; generator G is at contract M"`
  - Use `dev.emitkit.spec.lint.Severity` and `LintIssue` from spec-engine.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.TemplateOverridesTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): template override parsing and contract findings"`

### Task 2: Resolve overrides before built-in templates

- [ ] **Step 1: Write the failing test**

```java
class TemplatesOverrideTest {
  private static final TemplateOverrides HELLO = TemplateOverrides.fromRepoFiles(
      Map.of(".emitkit/templates/dummy/hello.mustache", "Override {{name}}\n"));

  @Test void overrideWinsOverBuiltIn() {
    assertThat(Templates.forGenerator("dummy", HELLO).render("hello", Map.of("name", "A")))
        .isEqualTo("Override A\n");
  }
  @Test void builtInUsedWhenNoOverrideForThatTemplate() {
    assertThat(Templates.forGenerator("dummy", HELLO).render("bye", Map.of("name", "A")))
        .isEqualTo("Bye A\n");
  }
  @Test void forGeneratorWithoutOverridesIsBuiltIn() {
    assertThat(Templates.forGenerator("dummy").render("hello", Map.of("name", "A")))
        .isEqualTo("Hello A\n");
  }
  @Test void overrideForOtherGeneratorIgnored() { /* key "other/hello" with generator "dummy" → "Hello A\n" */ }
  @Test void contractMarkerRendersNothing() {
    // source "{{! emitkit-contract: 1 }}\nHi\n" → render(..., Map.of()) equals "Hi\n"
  }
  @Test void missingVariableInOverride_throwsMustacheException() {
    assertThatThrownBy(() -> Templates.forGenerator("dummy", HELLO).render("hello", Map.of()))
        .isInstanceOf(MustacheException.class);
  }
  @Test void slowRender_failsWithTemplateLimit() {
    // override "{{#slow}}{{/slow}}" where context "slow" is a Mustache.Lambda that sleeps 2 s;
    // Templates.limited(..., Duration.ofMillis(200), 10_000_000)
    // → AppException whose code() is ErrorCode.TEMPLATE_LIMIT
  }
  @Test void outputOverLimit_failsWithTemplateLimit() {
    // Templates.limited("dummy", HELLO, Duration.ofSeconds(5), 4).render("hello", Map.of("name", "A"))
    // ("Override A\n" is 11 bytes) → AppException, code TEMPLATE_LIMIT, message contains "exceeds"
  }
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.TemplatesOverrideTest'`

- [ ] **Step 3: Implement** in `Templates.java`.
  - Keep `forGenerator(name)` as `forGenerator(name, TemplateOverrides.NONE)`. `forGenerator(name, null)` throws `NullPointerException`.
  - A `Templates` with no overrides for its generator must render byte-for-byte what v1 rendered (GEN-31 relies on this to keep every golden unchanged). Run that path through the same limits.
  - Add a constructor field for the overrides. Keep the existing `cache`, and add a second cache for override sources, keyed by template name.
  - `render`: look up `overrides.sourceOf(generator, template)`. If present, compile that source with the same `COMPILER`. Otherwise load `templates/{generator}/{template}.mustache` as today.
  - Run the render on a virtual thread with `Future.get(timeout)`. On `TimeoutException`, cancel the future and throw `TEMPLATE_LIMIT`. Unwrap `ExecutionException` and rethrow a `RuntimeException` cause as is. `MustacheException` must reach the caller unwrapped.
  - Render into a bounded writer: `template.execute(context, writer)` where the writer counts UTF-8 bytes as chars arrive and throws `AppException(TEMPLATE_LIMIT, "... output exceeds 10 MB")` as soon as the count passes `maxOutputBytes`. The render stops there instead of building a huge string first, and a timed-out render cannot grow memory without bound after `cancel(true)`.
  - Constants: `RENDER_TIMEOUT = Duration.ofSeconds(5)`, `MAX_OUTPUT_BYTES = 10 * 1024 * 1024`. `forGenerator` uses these; `limited` takes them as arguments.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.TemplatesOverrideTest' --tests 'dev.emitkit.gen.core.TemplatesTest'`

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): template resolver tries overrides first, with render limits"`

### Task 3: Context component, SPI defaults and the TEMPLATE_LIMIT error

- [ ] **Step 1: Write the failing test**

```java
// worker-app test (GeneratorSpiTest): the GeneratorRegistry built from the v1 generators
@Test void everyV1GeneratorDeclaresItsTemplateNameAndContract() {
  // templateName() is "typescript-sdk", "python-sdk", "java-sdk", "cli", "mcp", "docs", "workflows";
  // templateContractVersion() is 1 for each (the default)
}
@Test void defaultTemplateNameDerivesFromId() {
  // a test double with id() == GeneratorId.JAVA_SDK and no override → "java-sdk"
  // (CSHARP_SDK etc. do not exist until CFG-01, so the double uses a v1 id)
}
class GeneratorContextTest {
  @Test void fiveArgConstructorUsesNoOverrides() {
    var ctx = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());
    assertThat(ctx.templateOverrides()).isEqualTo(TemplateOverrides.NONE);
  }
  @Test void withTemplateOverrides_returnsCopyWithOverrides() {
    var base = new GeneratorContext(".emitkit/", "1.0.0", names(), List.of(), Optional.empty());
    var o = TemplateOverrides.fromRepoFiles(Map.of(".emitkit/templates/dummy/hello.mustache", "x"));
    var ctx = base.withTemplateOverrides(o);
    assertThat(ctx.templateOverrides()).isSameAs(o);
    assertThat(ctx.outputDir()).isEqualTo(".emitkit/");
    assertThat(base.templateOverrides()).isEqualTo(TemplateOverrides.NONE);
  }
  @Test void nullOverridesRejected() { /* base.withTemplateOverrides(null) → NullPointerException */ }
}
// worker-app: add to the existing @Nested WRK06RunGenerators group in
// backend/worker-app/src/test/java/dev/emitkit/worker/pipeline/WRK01PipelineRunnerTest.java. It already has a
// `behaviour` map per GeneratorId, `configure(...)`, `runner()`, `reload()` and the test
// unsafeGeneratorPath_failsRunWithoutWritingOutsideFiles that asserts failureCode GENERATOR_ERROR. Copy it:
@Test void templateLimit_failsRunWithTemplateLimitCode() {
  behaviour.put(GeneratorId.CLI, ctx -> { throw new AppException(ErrorCode.TEMPLATE_LIMIT, "template cli/index.ts output exceeds 10 MB"); });
  configure(List.of(OutputKind.CLI), List.of(), null);
  runner().run(runId);
  assertThat(reload().getStatus()).isEqualTo(RunStatus.FAILED);
  assertThat(reload().getFailureCode()).isEqualTo("TEMPLATE_LIMIT");
  assertThat(reload().getFailureMessage()).contains("exceeds 10 MB");
}
// The existing unsafeGeneratorPath test already pins that any other generator failure stays GENERATOR_ERROR.
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.GeneratorContextTest' :worker-app:test --tests 'dev.emitkit.worker.pipeline.WRK01PipelineRunnerTest' --tests 'dev.emitkit.worker.steps.GeneratorSpiTest'`

- [ ] **Step 3: Implement**
  - `Generator`: add the two default methods. Override `templateName()` in `TypeScriptSdkGenerator` and `PythonSdkGenerator` only.
  - `GeneratorContext`: add `TemplateOverrides templateOverrides` after `ai` (after `options` if CFG-01 is already on main; when the second of the two tickets merges, the canonical constructor becomes the seven-component form above and no intermediate constructor is kept). Null-check it in the compact constructor. Add the 5-argument constructor that delegates with `TemplateOverrides.NONE` (and `GeneratorOptions.DEFAULTS` if CFG-01 is on main), and `withTemplateOverrides(o)` that copies every other component. Existing v1 test call sites keep using the 5-argument constructor and do not change.
  - `ErrorCode`: add `TEMPLATE_LIMIT(422)` after `CHECK_FAILED`.
  - `RunGeneratorsStep.resultOf`: before the existing wrap, `if (cause instanceof AppException app && app.code() == ErrorCode.TEMPLATE_LIMIT) throw app;`.

- [ ] **Step 4: Run it — expect PASS** (same command as Step 2, plus `:generators:core:test` as a whole to confirm the v1 generators still compile)

- [ ] **Step 5: Commit**: `git commit -m "feat(gen): generator SPI names its templates; context carries overrides; TEMPLATE_LIMIT"`

### Task 4: README format checker

- [ ] **Step 1: Write the failing test**

```java
class TemplateReadmeTest {
  private static final String README = """
      # dummy templates

      Template contract version: 3

      Emits one file.

      ## Templates

      | Template | Output |
      |---|---|
      | `hello` | `hello.txt` |

      ## Context variables

      | Variable | Type | Description |
      |---|---|---|
      | `name` | string | who to greet |
      | `items` | list | one per item; `label` inside it |
      | `label` | string | item label, inside `items` |
      """;

  @Test void readsContractVersion() { assertThat(TemplateReadme.parse(README).contractVersion()).isEqualTo(3); }
  @Test void readsDocumentedVariables() {
    assertThat(TemplateReadme.parse(README).documentedVariables()).containsExactlyInAnyOrder("name", "items", "label");
  }
  @Test void missingContractLine_throws() { /* README without the line → IllegalArgumentException */ }
  @Test void missingContextTable_throws() { /* no "## Context variables" heading → IllegalArgumentException */ }
  @Test void tagNames_skipsCommentsPartialsAndClosers() {
    assertThat(TemplateReadme.tagNames("{{! c }}{{a}}{{#b}}{{.}}{{/b}}{{^c}}{{>p}}{{{d}}}{{&e}}"))
        .containsExactlyInAnyOrder("a", "b", "c", "d", "e");
  }
  @Test void tagNames_followsDelimiterSwitch() {
    // The v1 workflows templates start with {{=<% %>=}} so that GitHub's ${{ secrets.X }} stays literal text.
    assertThat(TemplateReadme.tagNames("{{=<% %>=}}\nname: <% name %>\n${{ secrets.NPM_TOKEN }} <%#x%><% y %><%/x%>"))
        .containsExactlyInAnyOrder("name", "x", "y");
  }
  @Test void tagNames_trimsWhitespaceInsideTags() { /* "{{ a }}{{# b }}" → a, b */ }
  @Test void templateNames_listsMustacheFilesWithNestedNames() {
    // TemplateReadme.templateNames("dummy") on the core test resources → ["bye", "hello"] (sorted, no ".mustache");
    // a generator with a subfolder lists "examples/curl" (checked for real in GEN-32's docs test)
  }
}
```

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.templates.TemplateReadmeTest'`

- [ ] **Step 3: Implement** `TemplateReadme` in testFixtures, package `dev.emitkit.gen.core.templates`.
  - `public record TemplateReadme(int contractVersion, Set<String> documentedVariables)` with `static TemplateReadme parse(String markdown)`.
  - `parse` reads the contract line with `^Template contract version: (\d+)$` (multiline). It reads the table under `## Context variables` and takes the first cell of each row when that cell is in backticks.
  - `static Set<String> tagNames(String mustacheSource)` scans the source left to right with the current delimiters (start `{{` and `}}`). It returns the trimmed names from `{{x}}`, `{{#x}}`, `{{^x}}`, `{{&x}}` and `{{{x}}}` (triple form only with the default delimiters), as written (a dotted name stays dotted). It skips `.`, comments, partials and closers. A set-delimiter tag (body starts and ends with `=`, such as `{{=<% %>=}}`) changes the delimiters for the rest of the source and is not a name; text that looks like a tag in the old delimiters afterwards is plain text. The three v1 workflows templates depend on this.
  - `static List<String> templateNames(String generator)` lists the `*.mustache` files under `templates/{generator}/` on the classpath (use `Thread.currentThread().getContextClassLoader().getResource("templates/" + generator)`, which is a directory in a module's own test run), recursively, as sorted names relative to that folder without `.mustache`, using `/` for subfolders. GEN-32 and every new generator's README test use it.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:core:test --tests 'dev.emitkit.gen.core.templates.TemplateReadmeTest'`

- [ ] **Step 5: Commit**: `git commit -m "test(gen): README format checker for template contracts"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-30`.
- [ ] The PR description states that `templateName()` derives from `GeneratorId` and that `TS_SDK` and `PY_SDK` override it, so new generators need no override unless their folder name differs.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The existing `TemplatesTest` and the v1 golden tests pass without edits.
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start, with the exact signatures in **Interfaces**.
