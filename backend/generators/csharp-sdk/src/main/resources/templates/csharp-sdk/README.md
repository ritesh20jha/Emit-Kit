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
| `resource.cs` | `Resources/{className}.cs`, one per tag, with an async method per operation |

A model file is rendered once for each type it declares: a named schema, or an inline object, allOf or
string enum named after its owner and property. A polymorphic union's file also holds its converter.

A resource file holds the operations of one tag; an untagged operation is in `DefaultApi`. Each method
takes its required parameters, then a required body, then an optional body, then its optional
parameters, then the cancellation token. It returns the 2xx response, if any. The client has one
property per resource class.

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
| `name` | string | `model-record.cs`, `model-enum.cs` and `model-union.cs`: the C# type name, which is also the file name without `.cs`; `methods` and `parameters` sections: the method name, `{Operation}Async`, or the parameter name |
| `hasBase` | boolean | `model-record.cs`: whether the record is a variant of a polymorphic union, which adds the union as its base |
| `base` | string | `model-record.cs`: the C# name of the union the record derives from; shown when `hasBase` is true |
| `description` | string | `model-record.cs`, `model-enum.cs`, `model-union.cs` and `properties`: the spec description on one line, as plain text; shown when `hasDescription` is true |
| `hasDescription` | boolean | `model-record.cs`, `model-enum.cs`, `model-union.cs` and `properties`: whether a description exists |
| `converter` | string | `model-union.cs`: the C# name of the converter class in the same file, `{name}Converter`, made unique like other type names |
| `discriminator` | string | `model-union.cs`: the discriminator property name as a C# string literal |
| `cases` | list | `model-union.cs`: one item per discriminator value, in document order; inside it `value` and `type` apply |
| `usesJsonNode` | boolean | `model-record.cs` and `resource.cs`: whether a property or a method type is `JsonNode`, which adds `using System.Text.Json.Nodes;` |
| `properties` | list | `model-record.cs`: one item per property, in schema order, never empty; inside it `jsonName`, `name`, `type`, `required`, `neverIgnored`, `hasDescription` and `description` apply |
| `jsonName` | string | `properties` section: the wire name as a C# string literal |
| `type` | string | `properties` section: the C# type, with `?` when the property is optional or nullable; `parameters` section: the same for a parameter; `cases` section: the C# type of the variant that the value selects |
| `required` | boolean | `properties` section: whether the property has the `required` keyword |
| `neverIgnored` | boolean | `properties` section: a required property that may be null, which gets `[JsonIgnore(Condition = JsonIgnoreCondition.Never)]` |
| `members` | list | `model-enum.cs`: one item per wire value, in schema order; inside it `member` and `value` apply |
| `member` | string | `members` section: the C# static member name, unique within the enum |
| `value` | string | `members` and `cases` sections: the wire value as a C# string literal; `query` section: the C# expression for the value, which is null when an optional value is not set |
| `client` | string | `resource.cs`: the client class name, which the resource class takes in its constructor |
| `className` | string | `resource.cs`: the resource class name, `{Tag}Api`, which is also the file name without `.cs`; `client.cs` `resources` section: the same |
| `hasModels` | boolean | `resource.cs`: whether the API has model files, which adds `using global::{namespace}.Models;` |
| `methods` | list | `resource.cs`: one item per operation, sorted by operation id; inside it `doc`, `name`, `returnType`, `hasResponse`, `responseType`, `httpMethod`, `path`, `query`, `hasHeaders`, `hasCookies`, `headerStatements`, `cookieStatements`, `parameters`, `body` and `security` apply |
| `doc` | string | `methods` section: the operation's summary on one line, or its method and path when it has none; written as a comment |
| `returnType` | string | `methods` section: the C# return type, `Task` or `Task<T?>` |
| `hasResponse` | boolean | `methods` section: whether the operation has a 2xx response with a schema |
| `responseType` | string | `methods` section: the C# type argument of `SendAsync`, `T?`, when `hasResponse` is true |
| `httpMethod` | string | `methods` section: the `HttpMethod` property that the verb names, such as `Get` |
| `path` | string | `methods` section: the path as a C# expression, a string literal or an interpolated string whose holes are the encoded path values |
| `query` | list | `methods` section: one item per query parameter, in declaration order; inside it `key` and `value` apply |
| `key` | string | `query` section: the wire name as a C# string literal |
| `-last` | boolean | `query` section: whether the item is the last one, which has no comma after it |
| `hasHeaders` | boolean | `methods` section: whether the method builds a `headers` list |
| `hasCookies` | boolean | `methods` section: whether the method builds a `cookies` list, which is sent as one `Cookie` header |
| `headerStatements` | list | `methods` section: the statements that add headers, in order; inside it `guarded`, `guard` and `text` apply |
| `cookieStatements` | list | `methods` section: the statements that add cookies, in order; inside it `guarded`, `guard` and `text` apply |
| `guarded` | boolean | `headerStatements` and `cookieStatements` sections: whether the statement runs only when `guard` is not null |
| `guard` | string | `headerStatements` and `cookieStatements` sections: the C# name of the parameter that the statement tests |
| `text` | string | `headerStatements` and `cookieStatements` sections: the C# statement that adds the header or cookie |
| `parameters` | list | `methods` section: one item per parameter of the signature, required ones first, then the body, then the optional ones; inside it `type`, `name` and `optional` apply |
| `optional` | boolean | `parameters` section: whether the parameter has `= null` |
| `body` | string | `methods` section: the C# argument for the request body, `body` or `null` when there is no JSON body |
| `security` | string | `methods` section: the C# security requirements, as a `string[][]` literal |
| `resources` | list | `client.cs`: one item per resource class, in tag order; inside it `className` and `property` apply |
| `property` | string | `resources` section: the client property that holds the resource class |
| `hasResources` | boolean | `client.cs`: whether the API has operations, which adds `using {namespace}.Resources;` |
