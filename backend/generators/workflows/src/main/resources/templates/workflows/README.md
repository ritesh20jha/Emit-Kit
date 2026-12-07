# workflows templates

Template contract version: 1

The workflows generator emits one GitHub Actions publish workflow for each requested SDK language:
npm for TypeScript, PyPI for Python and Maven for Java. The workflow files go under
`.github/workflows/` at the repository root, not under the output directory. Each job works in the
SDK's directory under the output directory. Paths in the table are relative to the repository root.

The templates switch to `<% %>` delimiters on their first line, so the `${{ ... }}` expressions in
them stay GitHub Actions syntax and are written out as they are. The only variables are `name` and
`workDir`, and the generator has already quoted each of them as a YAML string.

## Templates

| Template | Output |
|---|---|
| `publish-maven.yml` | `.github/workflows/emitkit-publish-maven.yml`, when `java` is a requested SDK language |
| `publish-npm.yml` | `.github/workflows/emitkit-publish-npm.yml`, when `typescript` is a requested SDK language |
| `publish-pypi.yml` | `.github/workflows/emitkit-publish-pypi.yml`, when `python` is a requested SDK language |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `name` | string | the workflow's `name:`, as a double-quoted YAML string including the quotes: `Publish {title} {language} SDK`, where `{title}` is the API title and `{language}` is `TypeScript`, `Python` or `Java`. Quotes, backslashes and control characters in the title are escaped |
| `workDir` | string | the job's `working-directory`, as a double-quoted YAML string including the quotes: `{outputDir}/sdk/{language}`, where `{language}` is `typescript`, `python` or `java` and the trailing slashes of the output directory are removed. `sdk/{language}` when the output directory is empty |
