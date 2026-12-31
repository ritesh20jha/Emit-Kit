# kotlin-sdk templates

Template contract version: 1

The Kotlin SDK generator emits a Gradle project under `sdk/kotlin/`: the build and settings files, an
`.editorconfig` that turns off the ktlint rules it cannot autocorrect, the client, its `ClientConfig`
DSL, `ApiException`, an internal `Transport.kt` with the shared request and decode functions, a
user-owned `custom/` stub and the SDK's README. Paths in the table are relative to `sdk/kotlin/`,
where `{package}` is the package path, with `/` for each `.`. Every generated file except the custom
stub is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `build.gradle.kts` | `build.gradle.kts` |
| `settings.gradle.kts` | `settings.gradle.kts` |
| `editorconfig` | `.editorconfig` |
| `client.kt` | `src/main/kotlin/{package}/{clientName}.kt` |
| `client-config.kt` | `src/main/kotlin/{package}/ClientConfig.kt` |
| `api-exception.kt` | `src/main/kotlin/{package}/ApiException.kt` |
| `transport.kt` | `src/main/kotlin/{package}/Transport.kt` |
| `model.kt` | `src/main/kotlin/{package}/model/{Name}.kt`, one per top-level schema that is not a string enum or a sealed union, and one per inline object with properties: a data class, a plain class, or a typealias |
| `model-enum.kt` | `src/main/kotlin/{package}/model/{Name}.kt`, one per string enum, top-level or inline |
| `model-union.kt` | `src/main/kotlin/{package}/model/{Name}.kt`, one per sealed union: a sealed interface |
| `custom.kt` | `src/main/kotlin/{package}/custom/CustomExtensions.kt` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `packageName` | string | the Kotlin package: the group and the artifact ID joined by `.`, each segment lower-cased and stripped to `[a-z0-9]`, `sdk` for an empty segment, `_` in front of a leading digit, and `_` after a hard keyword; as plain text in `package` lines. The model templates get the model package, `{package}.model` |
| `clientName` | string | client class name, PascalCase of the API title ending in `Client` |
| `title` | string | API title on one line, as plain text, safe inside a `//` comment |
| `version` | string | package version from the run, on one line, as plain text |
| `coordinates` | string | `group:artifact:version` as plain text, for the dependency line of the README |
| `groupLiteral` | string | the Gradle group as a Kotlin string literal |
| `artifactLiteral` | string | the artifact ID as a Kotlin string literal, used as the Gradle root project name |
| `versionLiteral` | string | the package version as a Kotlin string literal |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `defaultBaseUrlLiteral` | string | default base URL as a Kotlin string literal, `""` when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `credentials` | list | one item per security scheme the SDK can send, sorted by scheme name; inside it `scheme`, `schemeLiteral`, `setting`, `condition` and `apply` apply |
| `hasCredentials` | boolean | whether `credentials` has any item; the README prints the credentials list only then |
| `scheme` | string | `credentials` section: the security scheme name from the spec, as plain text |
| `schemeLiteral` | string | `credentials` section: the scheme name as a Kotlin string literal |
| `setting` | string | `credentials` section: a Markdown code span that names the `ClientConfig` member or `apiKeys` entry that holds the credential; the README writes it as is |
| `condition` | string | `credentials` section of `transport.kt`: Kotlin source of the expression that is true when the credential is set |
| `apply` | string | `credentials` section of `transport.kt`: Kotlin source of the statement that sends the credential on `request` |
| `imports` | list | `model.kt`, `model-enum.kt` and `model-union.kt`: the fully qualified names the file imports, one per `import` line; empty when none |
| `hasImports` | boolean | `model.kt` and `model-enum.kt`: whether `imports` has any item |
| `dataClass` | object | `model.kt`: the class to write, a data class or a plain class; absent for a typealias |
| `alias` | object | `model.kt`: the typealias to write; absent for a class |
| `name` | string | `model.kt`, `model-enum.kt` and `model-union.kt`: the model's Kotlin type name, which is safe as it is; inside a `properties` item, the property's Kotlin name |
| `properties` | list | `dataClass` section: one item per property, in order; empty for a plain class |
| `hasProperties` | boolean | `dataClass` section: whether the class has any property; without one it is a plain class |
| `hasSerialName` | boolean | `properties` section: whether the property needs a `@SerialName`, because its wire name differs from its Kotlin name; `dataClass` section: whether the class has a `@SerialName`, which it has when it is an option of a sealed union |
| `serialName` | string | `properties` section: the wire name as a Kotlin string literal; `dataClass` section: the wire value of a sealed union option as a Kotlin string literal |
| `supertypes` | list | `dataClass` section: one item per sealed interface the class implements, in order; empty when it implements none. Inside an item, `name` is the interface's Kotlin name |
| `multipleSupertypes` | boolean | `dataClass` section: whether `supertypes` has more than one item; a plain class then puts its interfaces on the lines after the colon |
| `discriminator` | string | `model-union.kt`: the wire name of the discriminator property, as a Kotlin string literal |
| `type` | string | `properties` section: Kotlin source of the property's type, with `?` when it is optional |
| `optional` | boolean | `properties` section: whether the property is nullable and defaults to `null` |
| `target` | string | `alias` section: Kotlin source of the type that the alias names |
| `entries` | list | `model-enum.kt`: one item per enum constant, in order |
| `literal` | string | `entries` section: the wire value as a Kotlin string literal |
| `member` | string | `entries` section: the constant's Kotlin name |
| `first` | boolean | `supertypes` section: whether the interface is the first one, which follows ` : ` on the header line |
| `last` | boolean | `entries` section: whether the constant is the last one, which no blank line follows; `supertypes` section: whether the interface is the last one, which no comma follows |
