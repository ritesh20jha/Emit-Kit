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
| `model-record.cs` | `Models/{name}.cs`, one per object or allOf with properties |
| `model-enum.cs` | `Models/{name}.cs`, one per string enum |
| `model-union.cs` | `Models/{name}.cs`, one per polymorphic union: a top-level oneOf with a discriminator whose options are all refs to named records that have the discriminator property, and none of which already belongs to an earlier union |

A model file is rendered once for each type it declares: a named schema, or an inline object, allOf or
string enum named after its owner and property. A polymorphic union's file also holds its converter.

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
| `name` | string | `model-record.cs`, `model-enum.cs` and `model-union.cs`: the C# type name, which is also the file name without `.cs` |
| `hasBase` | boolean | `model-record.cs`: whether the record is a variant of a polymorphic union, which adds the union as its base |
| `base` | string | `model-record.cs`: the C# name of the union the record derives from; shown when `hasBase` is true |
| `description` | string | `model-record.cs`, `model-enum.cs`, `model-union.cs` and `properties`: the spec description on one line, as plain text; shown when `hasDescription` is true |
| `hasDescription` | boolean | `model-record.cs`, `model-enum.cs`, `model-union.cs` and `properties`: whether a description exists |
| `converter` | string | `model-union.cs`: the C# name of the converter class in the same file, `{name}Converter`, made unique like other type names |
| `discriminator` | string | `model-union.cs`: the discriminator property name as a C# string literal |
| `cases` | list | `model-union.cs`: one item per discriminator value, in document order; inside it `value` and `type` apply |
| `usesJsonNode` | boolean | `model-record.cs`: whether a property has type `JsonNode`, which adds `using System.Text.Json.Nodes;` |
| `properties` | list | `model-record.cs`: one item per property, in schema order, never empty; inside it `jsonName`, `name`, `type`, `required`, `neverIgnored`, `hasDescription` and `description` apply |
| `jsonName` | string | `properties` section: the wire name as a C# string literal |
| `type` | string | `properties` section: the C# type, with `?` when the property is optional or nullable; `cases` section: the C# type of the variant that the value selects |
| `required` | boolean | `properties` section: whether the property has the `required` keyword |
| `neverIgnored` | boolean | `properties` section: a required property that may be null, which gets `[JsonIgnore(Condition = JsonIgnoreCondition.Never)]` |
| `members` | list | `model-enum.cs`: one item per wire value, in schema order; inside it `member` and `value` apply |
| `member` | string | `members` section: the C# static member name, unique within the enum |
| `value` | string | `members` and `cases` sections: the wire value as a C# string literal |
