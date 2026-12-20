# docs-site templates

Template contract version: 1

The docs-site generator renders each Markdown API doc as an HTML page under `{outputDir}docs-site/docs/`,
with a nav linking every page. Templates here do not escape HTML, so the generator escapes each value
in Java before it reaches the template. The one exception is `bodyHtml`, which is HTML already.

## Templates

| Template | Output |
|---|---|
| `page.html` | `{outputDir}docs-site/docs/{stem}.html`, one for each Markdown doc: `index` for `index.md`, then one for each tag page |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `titleHtml` | string | the page title: the plain text of its first level-1 heading, HTML-escaped. The file stem when there is no such heading |
| `bodyHtml` | string | the page body, rendered from Markdown as HTML: raw HTML escaped, unsafe URLs removed, relative `.md` links rewritten to pages |
| `indexHrefHtml` | string | the escaped base path of the site: the link back to the API reference |
| `nav` | list | one item per page, `index` first, then the tag pages. Each item has `hrefHtml` and `labelHtml` |
| `hrefHtml` | string | in each `nav` item: the escaped link to the page, base path included |
| `labelHtml` | string | in each `nav` item: the escaped title of the page |
