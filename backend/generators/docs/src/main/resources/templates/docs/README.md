# docs templates

Template contract version: 1

The docs generator emits Markdown API docs under `docs/v{version}/`: `index.md`, with the servers,
the tag list and the security schemes, and one `{tag}.md` page for each tag that has operations.
Each operation on a tag page has its parameters, request body fields, responses, response field
tables and four code examples. The example templates are not files of their own: each one is
rendered for each operation and placed in that operation's examples on the tag page, unless an AI
assistant supplies the examples for that operation. Paths in the table are relative to the output
directory. `{version}` in these paths is the version of the generation run, not the `version`
variable. `{tag}` is the tag name in kebab-case, made unique with `-2`, `-3` and so on.

## Templates

| Template | Output |
|---|---|
| `examples/curl` | not a file: the `#### curl` example of each operation on its tag page, `docs/v{version}/{tag}.md` |
| `examples/java` | not a file: the `#### Java` example of each operation on its tag page |
| `examples/python` | not a file: the `#### Python` example of each operation on its tag page |
| `examples/typescript` | not a file: the `#### TypeScript` example of each operation on its tag page |
| `index.md` | `docs/v{version}/index.md` |
| `tag.md` | `docs/v{version}/{tag}.md`, one per tag that has operations |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | `index.md`: the API title from the spec, on one line, with pipes escaped. `tag.md`: the tag name, the same way, as the page heading |
| `version` | string | `index.md`: the API version from the spec, on one line, with pipes escaped |
| `hasDescription` | boolean | `index.md`: whether the API has a description that is not blank. `tag.md`: whether the tag has one |
| `description` | string | `index.md` and `tag.md`: the API or tag description, trimmed, as Markdown. Inside `params`, `bodyFields`, `responses` and `fields` items it is that item's description, on one line with pipes escaped; empty when there is none |
| `apiTitle` | string | `tag.md`: the API title, on one line with pipes escaped, as the link text back to `index.md` |
| `hasServers` | boolean | `index.md`: whether the spec declares at least one server |
| `servers` | list | `index.md`, Servers section: one item per server, in the model's order. An item is the bullet text: the URL in backticks, then `: ` and the server description when it has one, on one line with pipes escaped |
| `hasSchemes` | boolean | `index.md`: whether the spec declares any security scheme |
| `schemes` | list | `index.md`, Authentication table: one item per security scheme. Inside it `name`, `type` and `details` apply |
| `tags` | list | `index.md`, Tags table: one item per tag page. Declared tags come first, in the order the spec lists them, then tags used only by operations, in first-seen order. Inside it `name`, `file` and `operations` apply |
| `name` | string | `index.md`: in `tags` items, the tag name; in `schemes` items, the security scheme name. `tag.md`: in `params`, `bodyFields` and `fields` items, the parameter or property name. Each is on one line with pipes escaped |
| `file` | string | `index.md`, `tags` items: the tag page's file name, such as `pets.md`, used as the link target |
| `operations` | string | `index.md`, `tags` items: the operation count as text, `1 operation` or `N operations` |
| `type` | string | `index.md`, `schemes` items: `API key`, `HTTP`, `OAuth 2.0` or `OpenID Connect`. `tag.md`, `params`, `bodyFields` and `fields` items: the schema as type text, such as `integer (int64)`, `string enum: a, b`, `array of Pet` or `Pet`, on one line with pipes escaped |
| `details` | string | `index.md`, `schemes` items: for an API key, the location as written in the spec, then the parameter name in backticks; for HTTP, `scheme` then the scheme name in backticks. Empty for OAuth 2.0 and OpenID Connect, and when the spec gives no location, parameter name or scheme |
| `ops` | list | `tag.md`: one item per operation of the tag, in the model's order. Inside it these apply: `operationId`, `deprecated`, `method`, `path`, `hasProse`, `prose`, `hasSecurity`, `security`, `hasParams`, `params`, `hasBody`, `contentType`, `bodyRequired`, `bodyType`, `hasBodyFields`, `bodyFields`, `hasResponses`, `responses`, `fieldTables`, `curl`, `typescript`, `python`, `java`, `hasNotes` and `notes` |
| `operationId` | string | `tag.md`: the operation id, as the section heading. The id is synthesized from the method and path when the spec gives none. Not escaped |
| `deprecated` | boolean | `tag.md`: whether the operation is deprecated. When true, the endpoint line starts with a bold Deprecated label |
| `method` | string | `tag.md`: the HTTP method in upper case, on the endpoint line. `examples/*`: the same value; `examples/curl` writes it bare, and the TypeScript, Python and Java examples write it inside double quotes |
| `path` | string | `tag.md`: the path as written in the spec, such as `/pets/{petId}`, on the endpoint line. Not escaped |
| `hasProse` | boolean | `tag.md`: whether the operation has a summary or a description that is not blank |
| `prose` | string | `tag.md`: the operation's summary and description, each trimmed, duplicates removed, joined by a blank line. Markdown, not escaped |
| `hasSecurity` | boolean | `tag.md`: whether the operation's effective security requirement names any scheme: its own, or the document's when it declares none |
| `security` | string | `tag.md`: every scheme name in that requirement, each in backticks, joined by `, ` after the Authentication label. Alternatives are not told apart |
| `hasParams` | boolean | `tag.md`: whether the operation has any parameter |
| `params` | list | `tag.md`: one item per parameter, in the model's order. Inside it `name`, `in`, `type`, `required` and `description` apply |
| `in` | string | `tag.md`, `params` items: where the parameter is sent: `path`, `query`, `header` or `cookie` |
| `required` | string | `tag.md`, `params`, `bodyFields` and `fields` items: `Yes` or `No`, whether the parameter or property is required |
| `hasBody` | boolean | `tag.md`: whether the operation has a request body. `examples/*`: whether the example sends one; when false, the example sends no body |
| `contentType` | string | `tag.md`: the request body media type as written in the spec, such as `application/json`. `examples/*`: the same text, placed inside the quotes the template writes around the `Content-Type` header. Not escaped |
| `bodyRequired` | string | `tag.md`: `Yes` or `No`, whether the request body is required |
| `bodyType` | string | `tag.md`: the request body schema as type text, such as `Pet`, `array of Pet` or `object`. Not escaped |
| `hasBodyFields` | boolean | `tag.md`: whether the request body schema has any properties to list |
| `bodyFields` | list | `tag.md`: one item per property of the request body schema. References, array items and all-of parts are resolved; one-of and primitive schemas have none. Inside it `name`, `type`, `required` and `description` apply |
| `hasResponses` | boolean | `tag.md`: whether the operation has any response |
| `responses` | list | `tag.md`: one item per response, in the order the spec lists them. Inside it `status`, `description` and `schema` apply |
| `status` | string | `tag.md`, `responses` items: the response key as written in the spec. `fieldTables` items: the same key, in the bold label above the field table. On one line with pipes escaped |
| `schema` | string | `tag.md`, `responses` items: the response schema as type text, on one line with pipes escaped; empty when the response has no schema |
| `fieldTables` | list | `tag.md`: one item per response whose schema has properties, in response order, under a bold `{status} response fields` label. Inside it `status` and `fields` apply |
| `fields` | list | `tag.md`, `fieldTables` items: one item per property of that response schema, resolved as for `bodyFields`. Inside it `name`, `type`, `required` and `description` apply |
| `curl` | string | `tag.md`: the curl example code of the operation, without its fence, from `examples/curl` or from an AI assistant with any surrounding code fence removed |
| `typescript` | string | `tag.md`: the TypeScript example code of the operation, without its fence, from `examples/typescript` or from an AI assistant with any surrounding code fence removed |
| `python` | string | `tag.md`: the Python example code of the operation, without its fence, from `examples/python` or from an AI assistant with any surrounding code fence removed |
| `java` | string | `tag.md`: the Java example code of the operation, without its fence, from `examples/java` or from an AI assistant with any surrounding code fence removed |
| `hasNotes` | boolean | `tag.md`: whether an AI assistant supplied notes for the operation that are not blank. Notes come only from an AI assistant |
| `notes` | string | `tag.md`: the AI assistant's notes for the operation, trimmed, as Markdown; empty when there are none |
| `urlShell` | string | `examples/curl`: the request URL as a single-quoted shell word, quotes included, with each single quote written as `'\''` |
| `urlJs` | string | `examples/typescript`, `examples/python`: the request URL as a single-quoted string literal, quotes included, with backslashes and single quotes escaped |
| `urlJava` | string | `examples/java`: the request URL as a double-quoted Java string literal, quotes included, with backslashes and double quotes escaped |
| `bodyShell` | string | `examples/curl`, used when `hasBody` is true: the sample JSON body as a single-quoted shell word, quotes included |
| `bodyJs` | string | `examples/typescript`, `examples/python`, used when `hasBody` is true: the sample JSON body as a single-quoted string literal, quotes included |
| `bodyJava` | string | `examples/java`, used when `hasBody` is true: the sample JSON body as a double-quoted Java string literal, quotes included |
