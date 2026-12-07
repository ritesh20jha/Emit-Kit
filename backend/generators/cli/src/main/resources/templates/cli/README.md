# cli templates

Template contract version: 1

The CLI generator emits a Commander-based TypeScript package under `cli/`: the entry point with the
global options, credentials and output handling, one module per tag under `src/commands/`, the
package metadata, and a README. The CLI calls the API with `fetch` and depends on no generated SDK.
Paths in the table are relative to `cli/`. Every file in the package is overwritten on each
generation run.

## Templates

| Template | Output |
|---|---|
| `command.ts` | `src/commands/{name}.ts`, one per command group |
| `index.ts` | `src/index.ts` |
| `package.json` | `package.json` |
| `tsconfig.json` | `tsconfig.json` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `titleLiteral` | string | `index.ts`: the API title, on one line, as a string literal (the program description) |
| `binLiteral` | string | `index.ts`, `package.json`: the command name, which is the npm name, as a string literal |
| `packageNameLiteral` | string | `package.json`: the npm package name, `{npmName}-cli` with the scope when there is one, as a string literal |
| `versionLiteral` | string | `index.ts`, `package.json`: the package version as a string literal |
| `defaultBaseUrlLiteral` | string | `index.ts`: the default base URL as a string literal, `""` when none |
| `securitySchemesLiteral` | string | `index.ts`: a TypeScript array of `[scheme name, Credential]` pairs for the schemes the CLI can fill, `[]` when none. OAuth2, OpenID Connect and HTTP bearer schemes are bearer credentials; API keys that name a header, query parameter or cookie are included. HTTP basic is left out |
| `groups` | list | `index.ts`: one item per command group, imported and registered; inside it `index` and `importPathLiteral` apply |
| `index` | number | `index.ts`, `groups` section: the group's position, which numbers its `registerGroup` import and call |
| `importPathLiteral` | string | `index.ts`, `groups` section: the group module's import path, `./commands/{name}.js`, as a string literal |
| `title` | string | `README.md`: the API title, on one line |
| `binName` | string | `README.md`: the command name, which is the npm name |
| `packageName` | string | `README.md`: the npm package name, the same as `packageNameLiteral` without quotes |
| `hasDefaultBaseUrl` | boolean | `README.md`: whether a default base URL exists |
| `defaultBaseUrl` | string | `README.md`: the default base URL as plain text, empty when none |
| `commands` | list | `README.md`: one item per command; inside it `text` applies |
| `text` | string | `README.md`, `commands` section: the command as typed, `{bin} {group} {operation}` |
| `nameLiteral` | string | `command.ts`: the command name as a string literal. At group level it is the group's name; inside `operations` it is the operation's name |
| `descriptionLiteral` | string | `command.ts`: a description as a string literal. At group level it is the group's description; inside `operations` it is the operation's help text, its summary, a blank line, then its description, or `METHOD path` when it has neither; inside `flags` it is the option's description |
| `operations` | list | `command.ts`: one item per operation in the group; inside it the fields of the `operations` section below apply |
| `hasSummary` | boolean | `command.ts`, `operations` section: whether the operation has a summary, which adds a `.summary(...)` call |
| `summaryLiteral` | string | `command.ts`, `operations` section: the operation's summary as a string literal, on one line |
| `flags` | list | `command.ts`, `operations` section: one item per option; inside it `required`, `flagLiteral` and `descriptionLiteral` apply |
| `required` | boolean | `command.ts`, `flags` section: whether the option is required, which uses `requiredOption`. True for a required parameter, a path parameter, and a required request body |
| `flagLiteral` | string | `command.ts`, `flags` section: the Commander flag as a string literal, such as `"--pet-id <value>"`; the request body flag is `"--json <body\|@file>"` |
| `methodLiteral` | string | `command.ts`, `operations` section: the HTTP method in upper case, as a string literal |
| `pathExpr` | string | `command.ts`, `operations` section: a TypeScript expression for the path. Literal text is quoted and joined with `+`; each declared path parameter is `encodeURIComponent(String(opts[...]))`. `""` when the path is empty |
| `securityLiteral` | string | `command.ts`, `operations` section: the operation's security requirement as a TypeScript array of alternatives, each an array of quoted scheme names; `[]` when it sends no credentials |
| `hasQuery` | boolean | `command.ts`, `operations` section: whether the operation has query parameters, which adds the `query` object |
| `query` | list | `command.ts`, `operations` section, when `hasQuery`: one item per query parameter; inside it `keyLiteral` and `valueExpr` apply |
| `hasHeaders` | boolean | `command.ts`, `operations` section: whether the operation has header parameters, which adds the `headers` object. `Authorization`, `Accept` and `Content-Type` parameters get no option |
| `headers` | list | `command.ts`, `operations` section, when `hasHeaders`: one item per header parameter; inside it `keyLiteral` and `valueExpr` apply |
| `hasCookies` | boolean | `command.ts`, `operations` section: whether the operation has cookie parameters, which adds the `cookies` object |
| `cookies` | list | `command.ts`, `operations` section, when `hasCookies`: one item per cookie parameter; inside it `keyLiteral` and `valueExpr` apply |
| `keyLiteral` | string | `command.ts`, `query`, `headers` and `cookies` sections: the parameter's name as a string literal |
| `valueExpr` | string | `command.ts`, `query`, `headers` and `cookies` sections: a TypeScript expression for the value, `opts["key"]`, where the key is the option's name in camelCase |
| `hasBody` | boolean | `command.ts`, `operations` section: whether the operation has a request body, which adds `body` and `contentType` |
| `contentTypeLiteral` | string | `command.ts`, `operations` section, when `hasBody`: the request body's media type as a string literal |
