# GEN-25 · Docs site generator + GitHub Pages workflow

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A `DocsSiteGenerator` emits a static site: a Scalar API reference page (pinned CDN version) that loads an OpenAPI document built from the model (with the examples from GEN-21), the Markdown API docs rendered as HTML pages, and a GitHub Pages workflow that deploys the site on `sdk/v*` tags.

**Lane:** GEN · **Depends on:** [CFG-01](CFG-01-config-v2-generators.md), [GEN-30](GEN-30-template-resolver.md), [GEN-21](GEN-21-example-synthesizer.md) · **Size budget:** ~600 changed lines (hard limit 1000) · **Branch:** `ticket/gen-25`

**Spec:** v2 §6.2 (Docs site row), §11 · **Flag:** `OUTPUT_DOCS_SITE` (enforced by CFG-01's config validation and `GeneratorSelection`; this ticket adds no second check)

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files

- Create: `backend/generators/docs-site/build.gradle.kts`
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/DocsSiteGenerator.java`
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/OpenApiDocument.java` (builds the OpenAPI 3.1 value tree from `ApiModel`)
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/MarkdownPages.java` (Markdown to HTML with commonmark, raw HTML escaped, `.md` links rewritten)
- Create: `backend/generators/docs-site/src/main/java/dev/emitkit/gen/docssite/package-info.java`
- Create: `backend/generators/docs-site/src/main/resources/templates/docs-site/` (`index.html.mustache`, `page.html.mustache`, `emitkit-docs-pages.yml.mustache`, and `README.md` in GEN-30 format)
- Create: `backend/generators/docs-site/src/test/java/dev/emitkit/gen/docssite/DocsSiteGeneratorTest.java`, `DocsSiteTemplateReadmeTest.java`
- Create: `backend/generators/docs-site/src/test/resources/golden/` (HTML and workflow snapshots; excluded from PR size)
- Modify: `backend/gradle/libs.versions.toml` (add `commonmark` and `commonmark-ext-gfm-tables`, both `0.24.0`)
- Modify: `backend/settings.gradle.kts` (include `generators:docs-site`)
- Modify: `backend/worker-app/build.gradle.kts`, `backend/worker-app/src/main/java/dev/emitkit/worker/steps/GeneratorRegistry.java` (register `new DocsSiteGenerator()`; one added line each)

This ticket does not touch `GeneratorContext`: the base path comes from CFG-01's `GeneratorOptions`.

## Interfaces

- **Consumes:**
  - `Generator`, `GeneratorContext`, `GeneratedFile`, `FileKind`, `GeneratorId.DOCS_SITE` (CFG-01).
  - `GeneratorContext.options()` → `GeneratorOptions.docsSiteBasePath()` (CFG-01; a nullable `String`, null when the project has none). `GeneratorContext.withOptions(...)` and `withTemplateOverrides(...)`, and the five-argument constructor, are the only context forms used here (CFG-01 and GEN-30).
  - From GEN-30: `Templates.forGenerator("docs-site", ctx.templateOverrides())` and `render(template, context)`. `DOCS_SITE` derives the folder `docs-site` through the SPI default `templateName()`. `TemplateReadme` (core testFixtures).
  - From GEN-21 (`dev.emitkit.gen.core`): `new ExampleSynthesizer(model.schemas())` with `requestExample(Operation)`, `responseExample(Operation, String)`, `synthesize(Schema)` and `static toJson(Object)`; `JsonSchemaRenderer`. The `example` component on `Parameter`.
  - `DocsGenerator` (`dev.emitkit.gen.docs`, public): `generate(model, ctx)` returns `{outputDir}docs/v{version}/index.md` and one `{outputDir}docs/v{version}/<stem>.md` per tag.
  - `GoldenFiles`, `FixtureSpecs` (core testFixtures).
- **Produces:**
  - `DocsSiteGenerator implements Generator`, id `GeneratorId.DOCS_SITE`.
  - Files under `{outputDir}docs-site/` (outputDir normalised like `DocsGenerator.docsRoot`; all `FileKind.GENERATED`):

| Path | Content |
|---|---|
| `docs-site/index.html` | Scalar API reference. Pinned `@scalar/api-reference` on `cdn.jsdelivr.net/npm/`. `data-url` is `{base}openapi.json`. Links to the Markdown pages. |
| `docs-site/openapi.json` | OpenAPI 3.1.0 document built from the model (below). |
| `docs-site/docs/<stem>.html` | One page per tag, from `DocsGenerator`'s Markdown, with a nav of all pages. |
| `docs-site/docs/index.html` | Page for `index.md`. |

  - Workflow at the repo root, `.github/workflows/emitkit-docs-pages.yml` (not under `outputDir`, like the workflows generator; `FileKind.GENERATED`).
  - **Base path:** `base` = `ctx.options().docsSiteBasePath()` normalised: null or blank gives `/`; otherwise runs of `/` collapse, and exactly one leading and one trailing `/` are kept (`emitkit` and `/a/b//` give `/emitkit/` and `/a/b/`). Every internal link and the `data-url` are `base` plus the site-relative path. With `/emitkit/` Scalar loads `/emitkit/openapi.json`.
  - **DocsGenerator call:** `new DocsGenerator().generate(model, siteCtx)` where `siteCtx = new GeneratorContext(ctx.outputDir(), ctx.version(), ctx.names(), ctx.sdkLanguages(), Optional.empty()).withOptions(ctx.options()).withTemplateOverrides(ctx.templateOverrides())`. The AI assistant is dropped on purpose, so one run never makes a second AI call; the site pages carry the static examples. User overrides of the docs templates still apply.
  - **Markdown pages:** commonmark with the GFM tables extension; `HtmlRenderer` with `escapeHtml(true)` and `sanitizeUrls(true)` (spec text is untrusted: no live tag, no `javascript:` link). Relative links ending `.md` (the tag table in `index.md` and the "Part of" link in each tag page) are rewritten to `base + "docs/" + stem + ".html"`, with `index.md` becoming `docs/index.html`. The page title is the first `# ` heading.
  - **HTML values:** Mustache here does not escape (`Templates` has HTML escaping off), so Java passes every value that lands in HTML text or an attribute already escaped (`&`, `<`, `>`, `"`, `'`). The Markdown body is the one value that is already HTML.
  - **`openapi.json`:** `openapi` `"3.1.0"`; `info` (`title` = `model.info().title()`, `version` = `ctx.version()`); `servers` from `model.servers()` (`url`, `description` when set); `paths`: one entry per path in model order, one method object per operation with `operationId`, `tags` (`[op.tag()]`), `summary`, `description`, `deprecated` (only when true), `parameters` (`name`, `in`, `required`, `description`, `schema`, `example` = `Parameter.example()` or `synthesize(schema)`), `requestBody` (`required`, `content` keyed by `contentType` with `schema` and `example` = `requestExample(op)`), `responses` (per status: `description` (`""` when null), and `content` keyed by `application/json` with `schema` and `example` = `responseExample(op, status)` when the response has a schema), and `security` (one `{"<scheme>": []}` object per alternative of `op.securityRequirements()`; an empty alternative is `{}`; the key is omitted when the list is empty). `components.schemas` = each `model.schemas()` entry through `JsonSchemaRenderer.render(schema, null)`. `components.securitySchemes`: `API_KEY` → `{type: "apiKey", in, name: paramName}`; `HTTP` → `{type: "http", scheme}`; `OAUTH2` and `OPENID_CONNECT` → `{type: "http", scheme: "bearer"}` (the model keeps no flows or discovery URL, so a valid `oauth2` object cannot be built; say so in the PR). A schema that is a top-level `RefSchema` becomes `{"$ref": "#/components/schemas/<name>"}` with `~` and `/` in the name escaped as `~0` and `~1`; any other schema is rendered inline by `JsonSchemaRenderer`. Written with `ExampleSynthesizer.toJson`.
  - **Workflow:** triggers on `push` of tags `sdk/v*`. Permissions `contents: read`, `pages: write`, `id-token: write`. Job `deploy` with `environment: github-pages`, `concurrency` group `pages`, steps in order:
    1. `actions/checkout@11bd71901bbe5b1630ceea73d27597364c9af683` (v4.2.2) with `persist-credentials: false`
    2. `actions/configure-pages@983d7736d9b0ae728b81ab479565c72886d7745b` (v5.0.0)
    3. `actions/upload-pages-artifact@56afc609e74202658d3ffba0e8f6dda462b719fa` (v3.0.1) with `path: "<outputDir>docs-site"`
    4. `actions/deploy-pages@d6db90164ac5ed86f2b6aed7e0febac5b3c0c03e` (v4.0.5), step `id: deployment`

    (The four SHAs were read from the GitHub API for those tags; re-check each with `gh api repos/<owner>/<repo>/git/ref/tags/<tag>` before merging and keep the tag in a trailing comment.) The template switches Mustache delimiters to `<% %>` (as the workflows templates do) so `${{ ... }}` stays plain text. Values go through a private `yamlString(String)` in `DocsSiteGenerator`, a copy of the double-quoted-scalar rules in `WorkflowsGenerator.yamlString` (the generators are separate modules, so no shared call). `<outputDir>` uses the `workDir` rule: trailing slashes trimmed, one `/` added when not empty, then `docs-site`.
  - **Scalar:** `@scalar/api-reference` pinned to one exact version chosen at implementation time (at least two weeks old; check with `npm view @scalar/api-reference versions`). No `latest`, no range.
  - Template contexts (documented in `templates/docs-site/README.md`, contract version 1): `index.html`: `titleHtml`, `dataUrlHtml`, `scalarSrcHtml`, `pages` (each `hrefHtml`, `labelHtml`); `page.html`: `titleHtml`, `bodyHtml`, `nav` (each `hrefHtml`, `labelHtml`), `indexHrefHtml`; `emitkit-docs-pages.yml`: `uploadPath` (YAML-quoted).

## Tasks

### Task 1: Module, OpenAPI document and base path

- [ ] **Step 1: Write the failing test**

`backend/generators/docs-site/src/test/java/dev/emitkit/gen/docssite/DocsSiteGeneratorTest.java`. `ctx(basePath)` is `new GeneratorContext(".emitkit/", "1.2.3", new PackageNames(null, null, null, null, null), List.of(), Optional.empty()).withOptions(new GeneratorOptions(basePath, false))`. `openApi(fixture)` parses `docs-site/openapi.json` of the generated files with the module's test `JsonMapper` (`tools.jackson.databind.json.JsonMapper`; add `testImplementation(libs.jackson.databind)`).

```java
class DocsSiteGeneratorTest {

  private final DocsSiteGenerator generator = new DocsSiteGenerator();

  @Test void idIsDOCS_SITE() { assertThat(generator.id()).isEqualTo(GeneratorId.DOCS_SITE); }

  @Test void openApiDocument_hasRequiredTopLevelKeys() {
    var doc = openApi("petstore");
    assertThat(doc.propertyNames()).contains("openapi", "info", "paths", "components");
    assertThat(doc.get("openapi").asText()).isEqualTo("3.1.0");
    assertThat(doc.get("info").get("version").asText()).isEqualTo("1.2.3");
  }
  @Test void openApiDocument_pathsMatchModelOperations() { /* every op appears under its path and lower-case method with its operationId */ }
  @Test void openApiDocument_topLevelRefStaysAReference() { /* petstore getPetById 200 schema -> {"$ref": "#/components/schemas/Pet"} */ }
  @Test void openApiDocument_refNamesAreJsonPointerEscaped() { /* a schema named "a/b" -> "#/components/schemas/a~1b" */ }
  @Test void openApiDocument_embedsExamples() { /* createPet request example == {"id":1,"name":"string","tag":"string"}; a Parameter.example is used over the synthesized value */ }
  @Test void openApiDocument_securitySchemesAndRequirements() { /* auth-schemes: apiKey/http/oauth2 mapped as in Interfaces; an empty alternative is {} */ }
  @Test void openApiDocument_isByteStable() { /* same model, same bytes */ }
  @Test void basePath_nullOrBlank_isSlash() { /* ctx(null) and ctx("  ") -> data-url "/openapi.json" */ }
  @Test void basePath_isNormalised() { /* "emitkit" -> "/emitkit/", "/a/b//" -> "/a/b/" */ }
  @Test void generatorDoesNotCallTheAiAssistant() { /* a ctx with an assistant that throws: output unchanged, assistant never called */ }
}
```

`DocsSiteTemplateReadmeTest`: same shape as GEN-32's tests (`readmeDeclaresTheGeneratorsContractVersion`, `everyTagUsedInABuiltInTemplateIsDocumented`, `everyBuiltInTemplateIsListed`) with `GENERATOR = "docs-site"` and `new DocsSiteGenerator().templateContractVersion()`.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test`
Expected: FAIL. The module does not exist yet (`Project 'generators:docs-site' not found`).

- [ ] **Step 3: Implement**

1. `settings.gradle.kts`: add `"generators:docs-site"` after `"generators:docs"`. `libs.versions.toml`: add `commonmark = "0.24.0"` and the two library aliases `commonmark` (`org.commonmark:commonmark`) and `commonmark-ext-gfm-tables` (`org.commonmark:commonmark-ext-gfm-tables`).
2. `build.gradle.kts`:

```kotlin
plugins {
    id("emitkit.java-conventions")
}

dependencies {
    api(project(":generators:core"))
    implementation(project(":generators:docs"))
    implementation(libs.commonmark)
    implementation(libs.commonmark.ext.gfm.tables)
    testImplementation(testFixtures(project(":generators:core")))
    testImplementation(libs.jackson.databind)
}
```

3. `OpenApiDocument.of(ApiModel, GeneratorContext)` builds the `LinkedHashMap`/`List` tree in the order listed in Interfaces. `DocsSiteGenerator.base(String)` does the normalisation.
4. Goldens with `-Dgolden.update=true`: `openapi.json` for `petstore`, `auth-schemes`, `multi-tag`. Read every golden before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test`
Expected: PASS (the page and workflow tests come in Tasks 2 and 3).

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): openapi 3.1 document with examples and base path"`

### Task 2: Markdown pages

- [ ] **Step 1: Write the failing test**

Add to `DocsSiteGeneratorTest`:

```java
@Test void everyDocsMarkdownFile_becomesAnHtmlPage() { /* docs-site/docs/<stem>.html for each docs/v1.2.3/<stem>.md; index.md -> docs/index.html */ }
@Test void rawHtmlInDescriptionIsEscaped() { /* a description with <script>alert(1)</script> renders as &lt;script&gt;, never a live tag */ }
@Test void javascriptLinkInDescriptionIsNeutralised() { /* [x](javascript:alert(1)) renders with an empty href */ }
@Test void markdownLinksBetweenPages_pointToHtml() { /* index.html has href="/emitkit/docs/pets.html"; pets.html "Part of" link -> /emitkit/docs/index.html (base "/emitkit/") */ }
@Test void pageNav_listsEveryPage() { /* nav in each page links to every page, base-prefixed */ }
@Test void apiTitleWithMarkup_isEscapedInTheHead() { /* info.title "<img src=x onerror=1>" appears escaped in <title> */ }
@Test void htmlSnapshot_petstore() { /* GoldenFiles for docs-site/docs/*.html and index.html */ }
```

Use `FixtureSpecs.load("petstore")` and build the changed-description model in the test with a copy of the model (records), not a new fixture file.

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test --tests 'dev.emitkit.gen.docssite.DocsSiteGeneratorTest'`
Expected: FAIL, no `docs/` pages are emitted yet.

- [ ] **Step 3: Implement**

1. `MarkdownPages`: `Parser.builder().extensions(List.of(TablesExtension.create())).build()`; `HtmlRenderer.builder().extensions(...).escapeHtml(true).sanitizeUrls(true)` with an `AttributeProvider` that rewrites an `a` element's relative `href` ending `.md` as described in Interfaces. Both flags are mandatory.
2. Call `DocsGenerator` with `siteCtx`. For each `.md` file, strip the `docs/v<version>/` prefix, render, and write `docs-site/docs/<stem>.html` through `page.html.mustache`.
3. Goldens. Read the HTML before committing.

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): render docs markdown as escaped html pages"`

### Task 3: Scalar index page, Pages workflow and registration

- [ ] **Step 1: Write the failing test**

Add to `DocsSiteGeneratorTest`:

```java
@Test void indexHtml_loadsPinnedScalarFromJsDelivr() { /* src="https://cdn.jsdelivr.net/npm/@scalar/api-reference@<x.y.z>" exact, no ^ ~ latest */ }
@Test void indexHtml_dataUrlUsesBasePath() { /* data-url="/emitkit/openapi.json" when base is /emitkit/ */ }
@Test void pagesWorkflow_isAtTheRepoRoot() { /* path ".github/workflows/emitkit-docs-pages.yml" even with outputDir ".emitkit/" */ }
@Test void pagesWorkflow_triggersOnSdkTags() { /* push.tags is exactly 'sdk/v*' */ }
@Test void pagesWorkflow_uploadPathFollowsOutputDir() { /* outputDir ".emitkit/" -> path ".emitkit/docs-site"; "" -> "docs-site" */ }
@Test void pagesWorkflow_actionsPinnedBySha() { /* every "uses:" line has @<40 hex chars> */ }
@Test void pagesWorkflow_keepsGithubExpressionsLiteral() { /* the text ${{ steps.deployment.outputs.page_url }} is present unchanged */ }
@Test void workflowAndIndexSnapshot() { /* golden for index.html and the workflow */ }
```

- [ ] **Step 2: Run it — expect FAIL**

Run: `cd backend && ./gradlew :generators:docs-site:test --tests 'dev.emitkit.gen.docssite.DocsSiteGeneratorTest'`
Expected: FAIL, `index.html` and the workflow are not emitted.

- [ ] **Step 3: Implement**

1. `index.html.mustache`: HTML5 page with `<script id="api-reference" data-url="{{{dataUrlHtml}}}"></script>` and `<script src="{{{scalarSrcHtml}}}"></script>`, plus a list of the Markdown pages. `scalarVersion` is a constant in the generator.
2. `emitkit-docs-pages.yml.mustache`: the workflow in Interfaces, with the `{{=<% %>=}}` switch on its first line and `<% uploadPath %>`.
3. Generate goldens. Read the workflow and `index.html` before committing.
4. Register: `implementation(project(":generators:docs-site"))` in `worker-app/build.gradle.kts`, `new DocsSiteGenerator()` in `GeneratorRegistry`, and a test in the existing registry test class: `new GeneratorRegistry().require(GeneratorId.DOCS_SITE)` is a `DocsSiteGenerator` (`require` is CFG-01's).

- [ ] **Step 4: Run it — expect PASS**

Run: `cd backend && ./gradlew :generators:docs-site:test && ./gradlew :worker-app:test --tests '*GeneratorRegistry*'`
Expected: PASS.

- [ ] **Step 5: Commit**: `git commit -m "feat(docs-site): scalar index, pages workflow and registration"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-25`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. The `DocsGenerator` goldens are unchanged.
- [ ] The feature is off by default behind `OUTPUT_DOCS_SITE` and on when the flag is on (the flag check itself lives in CFG-01).
- [ ] PR description lists what this ticket **Produces** so dependent tickets can start: the file tree under `docs-site/`, the Pages workflow path and trigger, and `DocsSiteGenerator` (`GeneratorId.DOCS_SITE`).

## Notes for the implementer

- **Raw spec.** The model is lossy and `ParseResult` keeps only a content hash, so the OpenAPI document is rebuilt from `ApiModel`. Fields the model does not keep (`externalDocs`, `callbacks`, `links`, OAuth flows) are dropped. Report any spec feature that the Scalar page then shows wrong.
- **Base path wiring.** `GeneratorOptions.docsSiteBasePath` is filled by CFG-01 from the project config. Nothing here reads the config directly.
- **Commonmark.** Both artifacts are pinned to `0.24.0` in `libs.versions.toml`. If that version is not on Maven Central, use the nearest older one.
- `docs-site` depends on the `docs` module only for `DocsGenerator`; do not copy its templates.
