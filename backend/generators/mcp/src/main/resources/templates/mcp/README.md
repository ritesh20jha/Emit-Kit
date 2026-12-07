# mcp templates

Template contract version: 1

The MCP generator emits a stdio Model Context Protocol server under `mcp/`: the server entry point
with the base URL and credential handling, the tool list with a JSON Schema input for each tool (one
tool per operation), the package metadata, and a README. Paths in the table are relative to `mcp/`.
Every file in the package is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `package.json` | `package.json` |
| `tsconfig.json` | `tsconfig.json` |
| `README.md` | `README.md` |
| `server.ts` | `src/server.ts` |
| `tools.ts` | `src/tools.ts` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | `README.md`: the API title, on one line |
| `packageNameLiteral` | string | `package.json`: the npm package name, `{npmName}-mcp` with the scope when there is one, as a JSON string literal |
| `binLiteral` | string | `package.json`: the executable name, `{npmName}-mcp`, as a JSON string literal; it stays apart from the CLI's command name |
| `serverNameLiteral` | string | `server.ts`: the name the server reports, the npm name with the scope when there is one, as a JSON string literal |
| `versionLiteral` | string | `package.json`, `server.ts`: the package version as a JSON string literal |
| `defaultBaseUrl` | string | `README.md`: the default base URL as plain text, empty when none |
| `defaultBaseUrlLiteral` | string | `server.ts`: the default base URL as a JSON string literal, `""` when none |
| `hasDefaultBaseUrl` | boolean | `README.md`: whether a default base URL exists |
| `securitySchemesJson` | string | `server.ts`: a JSON array of `[scheme name, credential]` pairs for the schemes the server can fill, `[]` when none. A credential is `{"kind": "bearer"}` for OAuth2, OpenID Connect and HTTP bearer schemes, or `{"kind": "apiKey", "in", "name"}` for an API key that names a header, query parameter or cookie. HTTP basic is left out |
| `toolsJson` | string | `tools.ts`: a JSON array with one object per tool, in operation order. Each has `name`, `description`, `method`, `path`, `params` (each with `name`, `arg` and `in`), `hasBody`, `security` and `inputSchema` |
