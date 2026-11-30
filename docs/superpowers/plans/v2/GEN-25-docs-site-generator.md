# GEN-25 · Docs site generator + GitHub Pages workflow

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `DocsSiteGenerator` emits a static site: a Scalar API reference page (pinned CDN version) that loads an OpenAPI document built from the model, the Markdown API docs rendered as HTML pages, and a GitHub Pages workflow that deploys the site on `sdk/v*` tags.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/gen-25`

**Spec:** v2 §6.2 (Docs site row), §11 · **Flag:** `OUTPUT_DOCS_SITE` (enforced by CFG-01's config validation and `GeneratorSelection`; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/docs-site/build.gradle.kts`
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/DocsSiteGenerator.java`
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/OpenApiDocument.java` (builds the OpenAPI 3.1 value tree from `ApiModel`)
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/MarkdownPages.java` (Markdown to HTML with commonmark, raw HTML escaped)
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/package-info.java`
- Create: `backend/generators/docs-site/src/main/resources/templates/docs-site/` (`index.html.mustache`, `page.html.mustache`, `emitkit-docs-pages.yml.mustache`, `README.md`)
- Create: `backend/generators/docs-site/src/test/java/dev/emitkit/gen/docssite/DocsSiteGeneratorTest.java`
- Create: `backend/generators/docs-site/src/test/resources/golden/` (HTML and workflow snapshots; excluded from PR size)
- Modify: `backend/gradle/libs.versions.toml` (add `commonmark` and `commonmark-ext-gfm-tables`, pinned, released at least two weeks before the change)
- Modify: `backend/generators/core/src/main/java/dev/emitkit/gen/core/GeneratorContext.java` (add `docsSiteBasePath`, see Task 1)
- Modify: `backend/settings.gradle.kts` (include `generators:docs-site`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new DocsSiteGenerator()`)

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.DOCS_SITE` (CFG-01).
  - `DocsGenerator` (`dev.emitkit.gen.docs`, public). Its `generate(model, ctx)` returns `docs/v{version}/index.md` and one `docs/v{version}/<stem>.md` per tag.
  - `JsonSchemaRenderer` (`dev.emitkit.gen.core`, moved by GEN-21).
  - `TemplateResolver` (GEN-30).
  - `GoldenFiles`, `FixtureSpecs` (core testFixtures).
- **Produces:**
  - `DocsSiteGenerator implements Generator`, id `GeneratorId.DOCS_SITE`.
  - `GeneratorContext.docsSiteBasePath()` (a `String`, default `"/"`). A 5-argument constructor stays and defaults it. The 6-argument canonical constructor is new. Config supplies `docs_site_base_path` (CFG-01 field).
  - Files under `{outputDir}docs-site/` (`FileKind.GENERATED`):

| Path | Content |
|---|---|
| `docs-site/index.html` | Scalar API reference. Pinned `@scalar/api-reference` version on `cdn.jsdelivr.net/npm/`. Loads `openapi.json` by `data-url`. Links to the Markdown pages. |
| `docs-site/openapi.json` | OpenAPI 3.1.0 document built from the model (see below). |
| `docs-site/docs/<stem>.html` | One page per tag, from `DocsGenerator`'s Markdown. Rendered with commonmark, raw HTML escaped. Includes a nav with all pages. |
| `docs-site/docs/index.html` | Page for the `index.md` from `DocsGenerator`. |

  - Base path. Every internal link and the `data-url` are prefixed with `docsSiteBasePath` (normalised: starts and ends with `/`, default `/`). With `/emitkit/` the Scalar page loads `/emitkit/openapi.json`.
  - Workflow, at the repo root `.github/workflows/emitkit-docs-pages.yml` (not under `outputDir`, like the workflows generator). Triggers on `push` of tags `sdk/v*`. Steps: checkout, `actions/configure-pages`, `actions/upload-pages-artifact` with `path: <outputDir>docs-site`, `actions/deploy-pages`. Actions are pinned by full commit SHA chosen at implementation time.
  - `openapi.json` shape: `openapi: "3.1.0"`, `info` (title, version = `ctx.version()`), `servers` from `model.servers()`, `paths` (one entry per path, one method object per operation with `operationId`, `tags`, `summary`, `parameters`, `requestBody`, `responses`, `security`), `components.schemas` from `model.schemas()` via `JsonSchemaRenderer`, `components.securitySchemes` from `model.securitySchemes()`. Response schemas use `$ref` to `components/schemas/<name>` when the response is a `RefSchema`, else inline.

## Tasks

### Task 1: Base path on the context and the OpenAPI document

- [ ] **Step 1: Write the failing test**

`backend/generators/docs-site/src/test/java/dev/emitkit/gen/docssite/DocsSiteGeneratorTest.java`:

```java
class DocsSiteGeneratorTest {

  private final DocsSiteGenerator generator = new DocsSiteGenerator();

  @Test void idIsDOCS_SITE() { assertThat(generator.id()).isEqualTo(GeneratorId.DOCS_SITE); }

  @Test void openApiDocument_hasRequiredTopLevelKeys() {
    var doc = openApi("petstore");
    assertThat(doc).containsKeys("openapi", "info", "paths", "components");
    assertThat(doc.get("openapi")).isEqualTo("3.1.0");
  }
  @Test void openApiDocument_pathsMatchModelOperations() { /* every op appears under its path and method */ }
  @Test void openApiDocument_refSchemasStayReferences() { /* response schema that is RefSchema -> {"$ref": "#/components/schemas/Pet"} */ }
  @Test void basePath_defaultsToSlash() { assertThat(new GeneratorContext(".emitkit/", "1.2.3", names(), List.of(), Optional.empty()).docsSiteBasePath()).isEqualTo("/"); }
  @Test void basePath_normalised() { /* "emitkit" -> "/emitkit/", "/a/b//" -> "/a/b/" */ }
}
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test`
Expected: FAIL. The module does not exist yet. `GeneratorContext` has no `docsSiteBasePath()` (compile error after the module is added).

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:docs-site"`.
2. `build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    implementation(project(":generators:docs"))
    implementation(libs.jackson.databind)
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    testImplementation(testFixtures(project(":generators:core")))
}
```

3. `GeneratorContext`: add a sixth component `String docsSiteBasePath`. The canonical constructor's compact body requires it non-null. Add a 5-argument constructor that passes `"/"`. Every existing 5-argument call site keeps compiling.
4. `OpenApiDocument.of(ApiModel, GeneratorContext)` builds the value tree in the order listed above. Use `JsonSchemaRenderer` for `components.schemas`. Serialise with `ExampleSynthesizer.toJson`.
5. Normalise `docsSiteBasePath` in `DocsSiteGenerator` (a private static `base(String)` that strips repeated slashes and adds one leading and one trailing slash).
6. Goldens with `-Dgolden.update=true`. Read every golden before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test :generators:core:test`
Expected: PASS. Existing core and generator tests pass unchanged.

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): openapi document and base path on the context"`

### Task 2: Markdown pages

- [ ] **Step 1: Write the failing test**

Add to `DocsSiteGeneratorTest`:

```java
@Test void everyDocsMarkdownFile_becomesAnHtmlPage() { /* docs-site/docs/<stem>.html for each docs/v*/<stem>.md */ }
@Test void rawHtmlInDescriptionIsEscaped() {
  // a description containing <script>alert(1)</script> renders as &lt;script&gt;, never a live tag
}
@Test void pageNav_listsEveryPage() { /* nav in each page links to every other page */ }
@Test void internalLinks_useBasePath() { /* with base "/emitkit/", href="/emitkit/docs/pets.html" */ }
@Test void htmlSnapshot_petstore() { GoldenFiles.assertMatches("petstore", generator...) }
```

Use a fixture that has a description with `<script>` in the spec or add one in a test-only model built with `FixtureSpecs.load("petstore")` plus a changed description. Do not add a fixture file for this.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test --tests 'dev.emitkit.gen.docssite.DocsSiteGeneratorTest'`
Expected: FAIL, no `docs/` pages are emitted yet.

- [ ] **Step 3: Implement**

1. `MarkdownPages` uses `Parser.builder().extensions(List.of(TablesExtension.create())).build()` and `HtmlRenderer.builder().escapeHtml(true).extensions(...)`. `escapeHtml(true)` is mandatory. Spec text is untrusted.
2. Call `new DocsGenerator().generate(model, ctx)` (the `DocsGenerator` output paths are `docs/v<version>/...`). Take each `.md` file and write the matching `docs-site/docs/<stem>.html`, stripping the `docs/v<version>/` prefix.
3. Render `page.html.mustache` through `TemplateResolver` with `title`, `body` (already HTML), `nav` (all pages, base-path prefixed), `basePath`, `scalarPath` (the index link).
4. Goldens. Read the HTML before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): render docs markdown as escaped html pages"`

### Task 3: Scalar index page, Pages workflow and registration

- [ ] **Step 1: Write the failing test**

Add to `DocsSiteGeneratorTest`:

```java
@Test void indexHtml_loadsPinnedScalarFromJsDelivr() { /* src="https://cdn.jsdelivr.net/npm/@scalar/api-reference@<exact version>" with no ^ ~ or latest */ }
@Test void indexHtml_dataUrlUsesBasePath() { /* data-url="/emitkit/openapi.json" when base is /emitkit/ */ }
@Test void pagesWorkflow_triggersOnSdkTags() { /* on.push.tags == ["sdk/v*"] */ }
@Test void pagesWorkflow_atRepoRootIgnoresOutputDir() { /* path .github/workflows/emitkit-docs-pages.yml even with outputDir ".emitkit/" */ }
@Test void pagesWorkflow_pathFollowsOutputDir() { /* upload path is "<outputDir>docs-site" */ }
@Test void pagesWorkflow_actionsPinnedBySha() { /* every "uses:" line has @<40 hex chars> */ }
@Test void workflowSnapshot() { /* golden */ }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test --tests 'dev.emitkit.gen.docssite.DocsSiteGeneratorTest'`
Expected: FAIL, `index.html` and the workflow are not emitted.

- [ ] **Step 3: Implement**

1. `index.html.mustache`: standard HTML5 page with `<script id="api-reference" data-url="{{dataUrl}}"></script>` and `<script src="https://cdn.jsdelivr.net/npm/@scalar/api-reference@{{scalarVersion}}"></script>`. `scalarVersion` is a constant in the generator, chosen at implementation time, at least two weeks old, exact. Do not use `latest`.
2. `emitkit-docs-pages.yml.mustache`: uses the `workDir` value from `ctx.outputDir()` (the same normalisation as `WorkflowsGenerator.workDir`) and the upload path. Use `yamlString` from `WorkflowsGenerator` (make it package-visible or copy its escaping rule into a shared helper in core; do not duplicate silently).
3. Generate goldens. Read the workflow and `index.html` before committing.
4. Register: add `implementation(project(":generators:docs-site"))` to `worker-app/build.gradle.kts`. Add `new DocsSiteGenerator()` to `GeneratorRegistry`.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): scalar index, pages workflow and registration"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-25`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The `DocsGenerator` goldens are unchanged.
- [ ] The feature is off by default behind `OUTPUT_DOCS_SITE` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the file tree under `docs-site/`, the Pages workflow path and trigger, `GeneratorContext.docsSiteBasePath()`, and `DocsSiteGenerator` (`GeneratorId.DOCS_SITE`).

## Notes for the implementer

- **Depends line.** The brief lists `CFG-01` and `GEN-30` only. This ticket also needs `GEN-21` (for `JsonSchemaRenderer` in core) and the `:generators:docs` module. Keep the Depends line as the brief has it, and report the gap. Until GEN-21 is merged, this ticket cannot compile.
- **Raw spec.** The docs site needs an OpenAPI document. The model is lossy and `ParseResult` keeps only a content hash, so the document is rebuilt from `ApiModel`. Fields the model does not keep (for example `externalDocs`, `callbacks`, `links`) are dropped. Report any spec feature that the Scalar page then shows wrong.
- **Base path wiring.** `GeneratorContext.docsSiteBasePath` is set from the CFG-01 config field `docs_site_base_path`. The worker call site that builds the context is not in this ticket (it belongs to CFG-01 or SRC-04). Until it is wired, the default `/` is used.
- **Commonmark versions.** Pick the versions at implementation time, released at least two weeks earlier, and pin them in `libs.versions.toml`.
