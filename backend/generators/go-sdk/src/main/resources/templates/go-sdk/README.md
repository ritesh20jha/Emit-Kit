# go-sdk templates

Template contract version: 1

The Go SDK generator emits a Go module under `sdk/go/`: `go.mod`, the client with its functional
options and credential options, the `APIError` type, `models.go` with the API's types, one service
file per tag with its operations, a user-owned `custom/` package stub, and the SDK's README. Paths in
the table are relative to `sdk/go/`. Every generated file except the custom stub is overwritten on
each generation run.

## Templates

| Template | Output |
|---|---|
| `go.mod` | `go.mod` |
| `client.go` | `client.go` |
| `errors.go` | `errors.go` |
| `models.go` | `models.go` |
| `service.go` | `{tag}_service.go`, one per tag |
| `custom-doc.go` | `custom/doc.go` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `packageName` | string | Go package name: the module path's last element, or the one before a `/vN` suffix, without a `.vN` suffix, reduced to lower-case letters and digits; `sdk` is added in front when it is empty or starts with a digit, and appended when it is a Go keyword, `main` or a predeclared identifier |
| `modulePath` | string | the configured Go module path, such as `github.com/acme/pets-sdk`, as written in `go.mod` and the install command |
| `clientName` | string | client type name, PascalCase of the API title ending in `Client`; used for the type, its constructor and the option types |
| `title` | string | API title on one line, as plain text |
| `version` | string | package version from the run, as plain text |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `defaultBaseUrlLiteral` | string | default base URL as a Go string literal, `""` when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `hasImports` | boolean | `models.go`: whether the import block is needed |
| `imports` | list | `models.go` and `service.go`: the import paths in use, sorted; each item is one `"{{{.}}}"` line of the import block |
| `hasBody` | boolean | `models.go`: whether there is any declaration after the header |
| `body` | string | `models.go`: the Go source of every type declaration, in schema order; `service.go`: the service's struct, its methods, then its options and inline types; no trailing newline |
| `hasServices` | boolean | `client.go`: whether the API has any operation, so that the client has service fields |
| `services` | list | `client.go`: one item per service, in order of first appearance; inside it `name`, `type` and `pad` apply |
| `name` | string | `services` section: the client's field for the service, such as `Pets` |
| `type` | string | `services` section: the service type, such as `PetsService`; in `client.go` the field type is `*` followed by it |
| `pad` | string | `services` section: the spaces after `name` that align the field names of the client struct |
| `securityOptions` | list | `client.go` and `README.md`: one item per credential option, sorted by scheme name; inside it `scheme`, `option`, `signature` and `text` apply |
| `scheme` | string | `securityOptions` section: the security scheme name from the spec |
| `option` | string | `securityOptions` section: the option function name, such as `WithBearerAuth` |
| `signature` | string | `securityOptions` section: the parameter list of the option function, such as `token string` |
| `text` | string | `securityOptions` section of `client.go`: the Go source of the option function, with its doc comment. A scheme whose option name clashes gets `Auth`, then `Auth2`, `Auth3` and so on, in scheme name order |
