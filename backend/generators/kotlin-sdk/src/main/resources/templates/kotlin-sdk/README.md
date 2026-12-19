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
| `custom.kt` | `src/main/kotlin/{package}/custom/CustomExtensions.kt` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `packageName` | string | the Kotlin package: the group and the artifact ID joined by `.`, each segment lower-cased and stripped to `[a-z0-9]`, `sdk` for an empty segment, `_` in front of a leading digit, and `_` after a hard keyword; as plain text in `package` lines |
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
