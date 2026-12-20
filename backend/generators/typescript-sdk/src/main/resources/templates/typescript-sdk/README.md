# typescript-sdk templates

Template contract version: 1

The TypeScript SDK generator emits a package under `sdk/typescript/`: the client with auth and
retries, the error classes, the schema types, one resource class per tag, the package metadata, and
a user-owned custom stub under `src/custom/`. Paths in the table are relative to `sdk/typescript/`.
Every file except the custom stub is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `client.ts` | `src/client.ts` |
| `errors.ts` | `src/errors.ts` |
| `index.ts` | `src/index.ts` |
| `custom-index.ts` | `src/custom/index.ts` |
| `types.ts` | `src/types.ts` |
| `resource.ts` | `src/resources/{file}.ts`, one per resource |
| `package.json` | `package.json` |
| `tsconfig.json` | `tsconfig.json` |
| `README.md` | `README.md` |
| `test-fake-transport.ts` | `test/fake-transport.ts`, when tests are generated |
| `test-resource.ts` | `test/{file}.test.ts`, one per resource, when tests are generated |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | API title from the spec, on one line, with `*/` escaped |
| `className` | string | client class name, ending in `Client`; inside `resources`, the resource class name |
| `packageName` | string | npm package name, scoped when the context has a scope |
| `packageNameLiteral` | string | `packageName` as a quoted string literal |
| `versionLiteral` | string | package version as a quoted string literal |
| `defaultBaseUrlLiteral` | string | default base URL as a quoted string literal, `""` when none |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `baseUrlAdvice` | string | sentence telling the caller which base URL to pass |
| `baseUrlErrorLiteral` | string | the client constructor's base URL error message as a quoted string literal |
| `hasApiKey` | boolean | whether the API declares an apiKey scheme the SDK can send |
| `hasBearer` | boolean | whether the API declares an HTTP bearer, OAuth2 or OpenID Connect scheme |
| `hasBasic` | boolean | whether the API declares an HTTP basic scheme |
| `securitySchemes` | list | one item per scheme the SDK can authenticate with (`client.ts`); inside it `text` applies |
| `text` | string | `securitySchemes` section: one scheme entry of `SECURITY_SCHEMES`, as TypeScript source |
| `resources` | list | one item per resource file (`client.ts`, `index.ts`); inside it `file` and `member` apply |
| `file` | string | `resources` section: file stem of the resource under `src/resources/` |
| `member` | string | `resources` section: client property that holds the resource |
| `declarations` | string | `types.ts`: the schema declarations |
| `tags` | string | `resource.ts`: the comma-separated tags the resource covers |
| `hasTypes` | boolean | `resource.ts`: whether the resource imports schema types |
| `typeList` | string | `resource.ts`: comma-separated schema type names imported from `types.ts` |
| `methods` | string | `resource.ts`: the source of the resource's methods |
| `generateTests` | boolean | `package.json`: whether the generated tests and their runner are included |
| `vitestVersionLiteral` | string | `package.json`: the test runner version as a quoted string literal |
| `describeLiteral` | string | `test-resource.ts`: the resource's `describe` title as a quoted string literal |
| `tests` | string | `test-resource.ts`: the source of the resource's test cases |
