# java-sdk templates

Template contract version: 1

The Java SDK generator emits a Gradle project under `sdk/java/`: the client with auth and retries,
the error classes, the model types, one resource class per tag, the build files, and a user-owned
custom package stub under `src/main/java/{packagePath}/custom/`. Paths in the table are relative to
`sdk/java/`. Files under `src/main/java/` other than `custom/` are overwritten on every generation
run.

## Templates

| Template | Output |
|---|---|
| `ApiException.java` | `src/main/java/{packagePath}/ApiException.java` |
| `Client.java` | `src/main/java/{packagePath}/{className}.java` |
| `ClientConfig.java` | `src/main/java/{packagePath}/ClientConfig.java` |
| `custom-package-info.java` | `src/main/java/{packagePath}/custom/package-info.java` |
| `exception-subclass.java` | `src/main/java/{packagePath}/{name}.java`, one per status family |
| `Model.java` | `src/main/java/{packagePath}/model/{Type}.java`, one per named schema that is not an alias; and `src/main/java/{packagePath}/resources/{Tag}Api.java`, one per resource |
| `build.gradle.kts` | `build.gradle.kts` |
| `settings.gradle.kts` | `settings.gradle.kts` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | API title from the spec, on one line, escaped for javadoc |
| `packageName` | string | base Java package: the Maven group id, then the artifact id as one lowercase letters-and-digits segment; in `Model.java`, the package of the file, `{packageName}.model` or `{packageName}.resources` |
| `packagePath` | string | `packageName` with `/` in place of `.`, used in the output paths |
| `className` | string | client class name, ending in `Client`; used in `Client.java`, `ClientConfig.java` and `README.md` |
| `groupId` | string | Maven group id |
| `artifactId` | string | Maven artifact id, letters, digits and `.`, `_`, `+`, `-` only |
| `version` | string | package version, with the same allowed characters as `artifactId` |
| `defaultBaseUrlLiteral` | string | default base URL as a Java string literal, `""` when none |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `baseUrlAdvice` | string | sentence telling the caller which base URL to pass |
| `baseUrlErrorLiteral` | string | the `build()` error message, `ClassName: baseUrl is required.` plus the advice, as a Java string literal |
| `hasApiKey` | boolean | whether the API declares an apiKey scheme the SDK can send: one that names a header, cookie or query parameter |
| `hasBearer` | boolean | whether the API declares an HTTP bearer, OAuth2 or OpenID Connect scheme |
| `hasBasic` | boolean | whether the API declares an HTTP basic scheme |
| `apiKeyCredentials` | list | `Client.java`: one item per apiKey scheme the SDK can send; inside it `text` applies |
| `bearerCredentials` | list | `Client.java`: one item per HTTP bearer, OAuth2 or OpenID Connect scheme; inside it `text` applies |
| `basicCredentials` | list | `Client.java`: one item per HTTP basic scheme; inside it `text` applies |
| `text` | string | `apiKeyCredentials`, `bearerCredentials` and `basicCredentials` sections of `Client.java`: the Java `credentials.put(...)` statement that registers one scheme |
| `accessors` | list | `Client.java`: one item per resource; inside it `member`, `resource` and `tags` apply |
| `member` | string | `accessors` section: the client method that returns the resource, with `_` added when it clashes with an `Object` method, `builder` or `mapper` |
| `resource` | string | `accessors` section: the resource class name, `{Tag}Api`, as imported and returned |
| `tags` | string | `accessors` section: the comma-separated tag names the resource covers, as javadoc text |
| `name` | string | `exception-subclass.java`: the exception class name, such as `NotFoundException` |
| `summary` | string | `exception-subclass.java`: the javadoc summary of the status family, such as `404 Not Found.` |
| `imports` | string | `Model.java`: the import lines of the file, each ending in `;`, then a blank line; empty when there are none |
| `body` | string | `Model.java`: the top-level type declaration, a record, an enum or a sealed interface |
