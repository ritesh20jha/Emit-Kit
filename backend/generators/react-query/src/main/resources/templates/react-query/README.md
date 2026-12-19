# react-query templates

Template contract version: 1

The React Query generator emits a `@tanstack/react-query` package under
`sdk/typescript-react-query/` on top of the generated TypeScript SDK. Paths in the table are
relative to `sdk/typescript-react-query/`. Every generated file is overwritten on each generation
run.

## Templates

| Template | Output |
|---|---|
| `package.json` | `package.json` |
| `tsconfig.json` | `tsconfig.json` |
| `keys.ts` | `src/keys.ts` |
| `hooks.ts` | `src/hooks/{file}.ts` |
| `index.ts` | `src/index.ts` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `nameLiteral` | string | `package.json`: React Query package name as a JSON string literal |
| `versionLiteral` | string | `package.json`: package version as a JSON string literal |
| `sdkPackageLiteral` | string | `package.json`, `keys.ts`, `hooks.ts`: TypeScript SDK package name as a string literal |
| `reactQueryVersionLiteral` | string | `package.json`: pinned `@tanstack/react-query` version as a JSON string literal |
| `clientClass` | string | `keys.ts`, `hooks.ts`: client class name exported by the TypeScript SDK |
| `hasResources` | boolean | `keys.ts`: whether the API model has at least one resource |
| `resources` | list | `keys.ts`: one item per SDK resource in model order |
| `member` | string | resource property name on the client class |
| `memberLiteral` | string | resource property name as a TypeScript string literal |
| `memberPascal` | string | `member` with its first letter upper-cased, used in `invalidate{memberPascal}` |
| `tagLiteral` | string | resource's first tag as a TypeScript string literal |
| `methods` | list | operations of the resource in model order |
| `name` | string | SDK method name on the resource class |
| `nameLiteral` | string | SDK method name as a TypeScript string literal |
| `keyName` | string | the method's entry in the resource's key factory: `name`, or `all2`, `all3`, ... for a method named `all` |
| `hookName` | string | package-unique hook function name (`use{Op}Query` or `use{Op}Mutation`) |
| `isQuery` | boolean | `true` for `GET` operations, `false` for all other HTTP methods |
| `hasQueries` | boolean | `hooks.ts`: whether the resource has any `GET` operations |
| `hasMutations` | boolean | `hooks.ts`: whether the resource has any non-`GET` operations |
| `aliasQueryClient` | boolean | `hooks.ts`: `true` when the SDK client class is itself named `QueryClient`; TanStack's `QueryClient` is then imported as `TanStackQueryClient` |
| `files` | list | `index.ts`: resource file stems under `src/hooks/` (without `.ts`) |
| `packageName` | string | `README.md`: React Query package name as plain text |
| `sdkPackage` | string | `README.md`: TypeScript SDK package name as plain text |
