# docs-site templates

Template contract version: 1

The docs-site generator emits a static site under `{outputDir}docs-site/`: the Scalar API reference
page, each Markdown API doc rendered as an HTML page with a nav linking every page, and a GitHub
Pages workflow. Templates here do not escape HTML, so the generator escapes each value in Java
before it reaches the template. The one exception is `bodyHtml`, which is HTML already.

The workflow file goes under `.github/workflows/` at the repository root, not under the output
directory. Its `uploadPath` is the site folder relative to the repository root. The workflow
template switches to `<% %>` delimiters on its first line, so the `${{ ... }}` expressions in it
stay GitHub Actions syntax and are written out as they are. Its `uploadPath` variable is already a
YAML string, quoted by the generator. Before its first deploy the repository needs two one-time
settings: Settings > Pages with Source set to GitHub Actions, and a tag rule for `sdk/v*` under
Settings > Environments > github-pages > Deployment branches and tags, since by default only the
default branch may deploy.

## Templates

| Template | Output |
|---|---|
| `index.html` | `{outputDir}docs-site/index.html`, the Scalar API reference page: it loads the OpenAPI file and links every Markdown page |
| `page.html` | `{outputDir}docs-site/docs/{stem}.html`, one for each Markdown doc: `index` for `index.md`, then one for each tag page |
| `emitkit-docs-pages.yml` | `.github/workflows/emitkit-docs-pages.yml` at the repository root: deploys the site to GitHub Pages on `sdk/v*` tags |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `titleHtml` | string | in `index.html`: the escaped API title. In `page.html`: the page title, the plain text of its first level-1 heading, HTML-escaped; the file stem when there is no such heading |
| `dataUrlHtml` | string | the escaped base path plus `openapi.json`: the URL the Scalar page loads the OpenAPI document from |
| `scalarSrcHtml` | string | the escaped URL of the pinned Scalar bundle on the jsDelivr CDN |
| `pages` | list | in `index.html`: one item per Markdown page, `index` first, then the tag pages. Each item has `hrefHtml` and `labelHtml` |
| `bodyHtml` | string | the page body, rendered from Markdown as HTML: raw HTML escaped, unsafe URLs removed, relative `.md` links rewritten to pages |
| `indexHrefHtml` | string | the escaped base path of the site: the link back to the API reference |
| `nav` | list | in `page.html`: one item per page, `index` first, then the tag pages. Each item has `hrefHtml` and `labelHtml` |
| `hrefHtml` | string | in each `pages` or `nav` item: the escaped link to the page, base path included |
| `labelHtml` | string | in each `pages` or `nav` item: the escaped title of the page |
| `uploadPath` | string | in `emitkit-docs-pages.yml`: the `path:` of the Pages artifact, as a double-quoted YAML string including the quotes: `{outputDir}/docs-site`, with the trailing slashes of the output directory removed. `docs-site` when the output directory is empty |
