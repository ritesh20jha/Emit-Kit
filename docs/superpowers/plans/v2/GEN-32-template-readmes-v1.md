# GEN-32 · Template READMEs for the v1 generators

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Every v1 generator has a `templates/{generator}/README.md` in the format fixed by GEN-30. A test checks that every context variable used in the generator's built-in templates is documented, and that the README declares the generator's contract version.

**Lane:** GEN · **Depends on:** [GEN-30](GEN-30-template-resolver.md) · **Size budget:** ~450 changed lines (hard limit 1000) · **Branch:** `ticket/gen-32`

**Spec:** v2 §6.3 (documented context variables) · **Flag:** none. The README is a file in the classpath; it changes no output.

**Global constraints & review focus:** see [README](README.md). They apply to every task below.

---

## Files
- Create: `backend/generators/typescript-sdk/src/main/resources/templates/typescript-sdk/README.md`
- Create: `backend/generators/python-sdk/src/main/resources/templates/python-sdk/README.md`
- Create: `backend/generators/java-sdk/src/main/resources/templates/java-sdk/README.md`
- Create: `backend/generators/cli/src/main/resources/templates/cli/README.md`
- Create: `backend/generators/mcp/src/main/resources/templates/mcp/README.md`
- Create: `backend/generators/docs/src/main/resources/templates/docs/README.md`
- Create: `backend/generators/workflows/src/main/resources/templates/workflows/README.md`
- Test: `backend/generators/typescript-sdk/src/test/java/dev/emitkit/gen/typescriptsdk/TypescriptSdkTemplateReadmeTest.java`
- Test: one class with the same shape in each of the other six modules (`PythonSdkTemplateReadmeTest`, `JavaSdkTemplateReadmeTest`, `CliTemplateReadmeTest`, `McpTemplateReadmeTest`, `DocsTemplateReadmeTest`, `WorkflowsTemplateReadmeTest`), each in its module's test package

Out of scope: the generator classes and their use of `Templates`. [GEN-31](GEN-31-template-overrides-pipeline.md) makes the v1 generators render through the resolver.

## Interfaces

- **Consumes:** `TemplateReadme` (core testFixtures, GEN-30 Task 4: `parse`, `tagNames`, `templateNames`); `Generator.templateName()` and `Generator.templateContractVersion()` (GEN-30; defaults, so the README contract version is `new <Generator>().templateContractVersion()`, which is 1 for every v1 generator).
- **Produces:**
  - One `README.md` per v1 generator at `templates/{generator}/README.md` in that module's resources, in the GEN-30 format: the `Template contract version: 1` line, a `## Templates` table listing every built-in `*.mustache` file with its output path, and a `## Context variables` table with one row per tag name.
  - The README is plain Markdown (no `.mustache` suffix), so `Templates` never renders it.
  - No change to generator classes, templates or output.

## Tasks

### Task 1: Documentation check for every v1 generator

- [ ] **Step 1: Write the failing test** (TypeScript shown; the other six follow the same shape with their own generator class and template folder)

```java
class TypescriptSdkTemplateReadmeTest {
  private static final String GENERATOR = "typescript-sdk";

  @Test void readmeDeclaresTheGeneratorsContractVersion() {
    var readme = TemplateReadme.parse(load(GENERATOR + "/README.md"));
    assertThat(readme.contractVersion())
        .isEqualTo(new TypeScriptSdkGenerator().templateContractVersion());
  }
  @Test void everyTagUsedInABuiltInTemplateIsDocumented() {
    var readme = TemplateReadme.parse(load(GENERATOR + "/README.md"));
    var used = new TreeSet<String>();
    for (String template : TemplateReadme.templateNames(GENERATOR)) {   // every *.mustache under templates/{GENERATOR}/ (GEN-30)
      used.addAll(TemplateReadme.tagNames(load(GENERATOR + "/" + template + ".mustache")));
    }
    assertThat(used).isNotEmpty();
    assertThat(readme.documentedVariables()).containsAll(used);
  }
  @Test void everyBuiltInTemplateIsListed() {
    // each name from TemplateReadme.templateNames(GENERATOR) appears in the ## Templates table as `name`
    // (the table is the lines under "## Templates" up to the next "## "; the first cell is the name in backticks).
    // Docs lists examples/curl, examples/java, examples/python, examples/typescript, index.md and tag.md.
  }
  @Test void readmeIsNotRenderedAsATemplate() {
    // Templates.forGenerator(GENERATOR).render("README", Map.of()) throws IllegalArgumentException ("Template not found")
    // (README.md has no .mustache suffix; README.md.mustache is a different template for the generated SDK README)
  }
}
```

`load(path)` is a private three-line helper reading `templates/` + path from the classpath as UTF-8 (fails with the path in the message when absent).

- [ ] **Step 2: Run it — expect FAIL**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test --tests '*TypescriptSdkTemplateReadmeTest'` (and the same for the other six modules)

- [ ] **Step 3: Implement** the seven README files. For each generator:
  - List every `*.mustache` under its template folder in `## Templates`, with its output path.
  - Document every tag name from those templates in `## Context variables`, using the rules in GEN-30. For a loop-local name, say which section it belongs to.
  - Read the generator's view class (for example `TsClientView`, `PyClientView`, `JavaClientView`) for real types and descriptions. Do not guess.
  - Write `Template contract version: 1` as the README's contract line.
  - Variables the templates list from the generator's views are not in the model's names: read the template, not the spec. The workflows templates switch delimiters to `<% %>`; document `name` and `workDir` only, never `secrets.*`.
  - The README's own path is `templates/{generator}/README.md`. The CLI, MCP, TypeScript, Python and Java generators also have `README.md.mustache` (the README of the generated package); the two files do not collide.

- [ ] **Step 4: Run it — expect PASS**

  Run: `cd backend && ./gradlew :generators:typescript-sdk:test :generators:python-sdk:test :generators:java-sdk:test :generators:cli:test :generators:mcp:test :generators:docs:test :generators:workflows:test --tests '*TemplateReadmeTest'`

- [ ] **Step 5: Commit**: `git commit -m "docs(gen): template READMEs for the v1 generators, checked by tests"`

---

## Done when

- [ ] All tasks above are committed on `ticket/gen-32`.
- [ ] CI is green, including `scripts/pr-size.sh` (≤ 1000 counted lines) and the v1 suite. No v1 golden changes.
- [ ] The feature is off by default behind `TEMPLATE_OVERRIDES` (GEN-31). This ticket adds documentation and a check only.
- [ ] PR description lists the seven README paths and the contract version each declares, so the docs publishing ticket can use them.

## Review focus

- The check runs on the generator's built-in templates, not on the README. A new template with an undocumented tag fails its module's test.
- The README contract version must equal `templateContractVersion()`. Bumping the generator's version without updating the README fails the test.
