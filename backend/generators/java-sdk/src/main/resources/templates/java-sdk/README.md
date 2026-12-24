# java-sdk templates

Template contract version: 1

The Java SDK generator emits a Gradle project under `sdk/java/`: the client with auth and retries,
the error classes, the model types, one resource class per tag, the build files, and a user-owned
custom package stub under `src/main/java/{packagePath}/custom/`. Paths in the table are relative to
`sdk/java/`. Every file except the custom stub is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `ApiException.java` | `src/main/java/{packagePath}/ApiException.java` |
| `Client.java` | `src/main/java/{packagePath}/{className}.java` |
| `ClientConfig.java` | `src/main/java/{packagePath}/ClientConfig.java` |
| `custom-package-info.java` | `src/main/java/{packagePath}/custom/package-info.java` |
| `exception-subclass.java` | `src/main/java/{packagePath}/{name}.java`, one per status family |
| `Model.java` | `src/main/java/{packagePath}/model/{Type}.java`, one per named schema that is not an alias; and `src/main/java/{packagePath}/resources/{Tag}Api.java`, one per resource |
| `FakeHttpClient.java` | `src/test/java/{packagePath}/FakeHttpClient.java`, only when generated tests are on |
| `ResourceTest.java` | `src/test/java/{packagePath}/{Tag}ApiTest.java`, one per resource, only when generated tests are on |
| `build.gradle.kts` | `build.gradle.kts` |
| `settings.gradle.kts` | `settings.gradle.kts` |
| `README.md` | `README.md` |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | API title from the spec, on one line, escaped for javadoc |
| `packageName` | string | base Java package: the Maven group id, then the artifact id as one lowercase letters-and-digits segment; in `Model.java`, the package of the file, `{packageName}.model` or `{packageName}.resources` |
| `packagePath` | string | `packageName` with `/` in place of `.`, used in the output paths |
| `className` | string | client class name, ending in `Client`; used in `Client.java`, `ClientConfig.java`, `README.md` and `ResourceTest.java` |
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
| `text` | string | `apiKeyCredentials`, `bearerCredentials` and `basicCredentials` sections of `Client.java`: the Java `credentials.put(...)` statement that registers one scheme; `assertions` section of `ResourceTest.java`: the Java statement of one check on the request |
| `accessors` | list | `Client.java`: one item per resource; inside it `member`, `resource` and `tags` apply |
| `member` | string | `accessors` section: the client method that returns the resource, with `_` added when it clashes with an `Object` method, `builder` or `mapper` |
| `resource` | string | `accessors` section: the resource class name, `{Tag}Api`, as imported and returned; in `ResourceTest.java`, the class under test |
| `tests` | list | `ResourceTest.java`: one item per operation of the resource; inside it `testName`, `status`, `responseLiteral`, `credentials`, `call` and `assertions` apply |
| `testName` | string | `tests` section: the test method name, the resource method name without a trailing `_` |
| `status` | integer | `tests` section: the HTTP status the fake client answers with |
| `responseLiteral` | string | `tests` section: the fake response body as a Java string literal, `""` when the operation has no response body |
| `credentials` | string | `tests` section: the builder call that sets the operation's one credential, such as `.bearerToken("test-token")`; empty when there is none |
| `call` | string | `tests` section: the Java statement that calls the operation through the client, at four spaces of indent |
| `assertions` | list | `tests` section: one item per check on the recorded request, in order; inside it `text` applies |
| `tags` | string | `accessors` section: the comma-separated tag names the resource covers, as javadoc text |
| `generateTests` | boolean | whether generated tests are on; `build.gradle.kts` adds the JUnit dependencies and `useJUnitPlatform()` only then, so a repository override of `build.gradle.kts` must keep the `{{#generateTests}}` JUnit block or the generated tests have no JUnit on their classpath |
| `junitVersion` | string | the JUnit BOM version for the test dependencies in `build.gradle.kts` |
| `name` | string | `exception-subclass.java`: the exception class name, such as `NotFoundException` |
| `summary` | string | `exception-subclass.java`: the javadoc summary of the status family, such as `404 Not Found.` |
| `imports` | string | `Model.java` and `ResourceTest.java`: the import lines of the file, each ending in `;`, then a blank line; empty when there are none |
| `body` | string | `Model.java`: the top-level type declaration, a record, an enum or a sealed interface |
