# csharp-sdk templates

Template contract version: 1

The C# SDK generator emits a .NET 8 project under `sdk/csharp/`: the project file, the client with
its request transport, `ClientOptions`, `ApiException`, an internal `Transport` class, a user-owned
`Custom/` stub and the SDK's README. Paths in the table are relative to `sdk/csharp/`. Every
generated file except the custom stub is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `project.csproj` | `{packageId}.csproj` |
| `client.cs` | `{clientName}.cs` |
| `client-options.cs` | `ClientOptions.cs` |
| `api-exception.cs` | `ApiException.cs` |
| `transport.cs` | `Internal/Transport.cs` |
| `custom-client.cs` | `Custom/CustomClient.cs` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `packageId` | string | the NuGet package ID, as configured; used as the `.csproj` file name and in `PackageId` |
| `namespace` | string | the C# namespace: the package ID with each character outside `[A-Za-z0-9_]` replaced by `_`, `_` in front of a segment that starts with a digit, and `@` in front of a C# keyword |
| `clientName` | string | client class name, PascalCase of the API title ending in `Client` |
| `title` | string | API title on one line, as plain text |
| `version` | string | package version from the run, as plain text |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `defaultBaseUrlLiteral` | string | default base URL as a C# string literal, `""` when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `credentials` | list | one item per security scheme the SDK can send, sorted by scheme name; inside it `scheme`, `schemeLiteral`, `setting`, `condition` and `apply` apply |
| `scheme` | string | `credentials` section: the security scheme name from the spec, as plain text |
| `schemeLiteral` | string | `credentials` section: the scheme name as a C# string literal |
| `setting` | string | `credentials` section: a Markdown code span that names the `ClientOptions` member or `ApiKeys` entry that holds the credential; the README writes it as is |
| `condition` | string | `credentials` section of `client.cs`: C# source of the expression that is true when the credential is set |
| `apply` | string | `credentials` section of `client.cs`: C# source of the statement that sends the credential |
