# mock templates

Template contract version: 1

The mock generator emits a Node (Hono) mock server under `mock/`: the server entry point, the route
table, the request validator, the example and request-schema data, the package metadata, a
Dockerfile and a README. Paths in the table are relative to `mock/`. Every file in the package is
overwritten on each generation run. `validate.ts` takes no context variables.

## Templates

| Template | Output |
|---|---|
| `package.json` | `package.json` |
| `tsconfig.json` | `tsconfig.json` |
| `Dockerfile` | `Dockerfile` |
| `README.md` | `README.md` |
| `server.ts` | `src/server.ts` |
| `routes.ts` | `src/routes.ts` |
| `validate.ts` | `src/validate.ts` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `nameLiteral` | string | `package.json`: the npm package name, `{npmName}-mock` with the scope when there is one, as a JSON string literal |
| `versionLiteral` | string | `package.json`: the package version as a JSON string literal |
| `port` | number | `server.ts`, `Dockerfile`, `README.md`: the port the server listens on by default |
| `nodeImage` | string | `Dockerfile`: the Node image both stages run on |
| `title` | string | `README.md`: the API title, on one line |
| `routes` | list | `routes.ts`, `README.md`: one item per operation, in registration order; inside it `methodLiteral`, `pathLiteral` and `idLiteral` apply in `routes.ts`, and `methodCell`, `pathCell` and `operationIdCell` in `README.md` |
| `methodLiteral` | string | `routes.ts`, `routes` section: the HTTP method as a JSON string literal |
| `pathLiteral` | string | `routes.ts`, `routes` section: the path with `:name` parameters as a JSON string literal |
| `idLiteral` | string | `routes.ts`, `routes` section: the operation id as a JSON string literal |
| `methodCell` | string | `README.md`, `routes` section: the HTTP method as a Markdown table cell, with pipes escaped |
| `pathCell` | string | `README.md`, `routes` section: the path with `:name` parameters as a table cell, in a code span unless it holds a backtick |
| `operationIdCell` | string | `README.md`, `routes` section: the operation id as a table cell, in a code span unless it holds a backtick |
