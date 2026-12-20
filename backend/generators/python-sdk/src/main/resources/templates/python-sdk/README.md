# python-sdk templates

Template contract version: 1

The Python SDK generator emits a package under `sdk/python/`: the sync and async clients with auth
and retries (`{packageDir}/client.py`), the error classes, the Pydantic models, one resource module
per tag, the package metadata, and a user-owned custom stub under `{packageDir}/custom/`, where
`{packageDir}` is the importable package directory. Paths in the table are relative to
`sdk/python/`. Every file except the custom stub is overwritten on each generation run.

## Templates

| Template | Output |
|---|---|
| `__init__.py` | `{packageDir}/__init__.py` |
| `client.py` | `{packageDir}/client.py` |
| `errors.py` | `{packageDir}/errors.py` |
| `models.py` | `{packageDir}/models.py` |
| `resource.py` | `{packageDir}/resources/{module}.py`, one per resource |
| `custom__init__.py` | `{packageDir}/custom/__init__.py` |
| `pyproject.toml` | `pyproject.toml` |
| `README.md` | `README.md` |
| `conftest.py` | `tests/conftest.py`, when tests are generated |
| `test_resource.py` | `tests/test_{module}.py`, one per resource, when tests are generated |

## Context variables

| Variable | Type | Description |
|---|---|---|
| `title` | string | API title from the spec, on one line, as plain text |
| `docTitle` | string | API title escaped for a docstring |
| `className` | string | sync client class name; in `resources` and in `resource.py`, the resource class name |
| `asyncClassName` | string | async client class name; in `resources` and in `resource.py`, the async resource class name |
| `packageDir` | string | importable package directory, from the PyPI name with `-` replaced by `_` |
| `packageName` | string | PyPI distribution name |
| `packageNameLiteral` | string | `packageName` as a quoted string literal |
| `versionLiteral` | string | package version as a quoted string literal |
| `descriptionLiteral` | string | one-line package description as a quoted string literal |
| `defaultBaseUrlLiteral` | string | default base URL as a quoted string literal, `""` when none |
| `defaultBaseUrl` | string | default base URL as plain text, empty when none |
| `hasDefaultBaseUrl` | boolean | whether a default base URL exists |
| `baseUrlAdvice` | string | sentence telling the caller which base URL to pass |
| `baseUrlErrorLiteral` | string | the sync client's base URL error message as a quoted string literal |
| `maxRetriesErrorLiteral` | string | the sync client's retry validation message as a quoted string literal |
| `asyncBaseUrlErrorLiteral` | string | the async client's base URL error message as a quoted string literal |
| `asyncMaxRetriesErrorLiteral` | string | the async client's retry validation message as a quoted string literal |
| `hasApiKey` | boolean | whether the API declares an apiKey scheme the SDK can send: one that names a header, cookie or query parameter |
| `hasBearer` | boolean | whether the API declares an HTTP bearer, OAuth2 or OpenID Connect scheme |
| `hasBasic` | boolean | whether the API declares an HTTP basic scheme |
| `schemeLocations` | list | one item per scheme whose credential the client sends (`client.py`); inside it `text` applies |
| `text` | string | `schemeLocations` section: one entry of the client's scheme table; `generatedNames` section: one top-level name, without quotes (the template adds them); `lines` section: one line of a method body in `resource.py` |
| `resources` | list | one item per resource module (`client.py`); inside it `module`, `attribute`, `className` and `asyncClassName` apply |
| `module` | string | `resources` section: module file stem under `resources/` |
| `attribute` | string | `resources` section: client attribute that holds the resource |
| `modelNames` | list | models the package re-exports (`__init__.py`); inside it `importText` and `exportName` apply |
| `importText` | string | `modelNames` section: the import text of one model |
| `exportName` | string | `modelNames` section: the name one model is exported under |
| `hasModelNames` | boolean | whether the package re-exports any model |
| `generatedNames` | list | every top-level name the package defines, sorted (`__init__.py`); inside it `text` applies |
| `hasExample` | boolean | whether the API has an operation for the README example |
| `exampleAttribute` | string | client attribute of the example's resource |
| `exampleMethod` | string | method name of the example |
| `exampleArgs` | string | placeholder values for the example's required arguments |
| `hasImports` | boolean | `models.py`: whether the module has imports |
| `imports` | string | `models.py`, `resource.py` and `test_resource.py`: the import block |
| `body` | string | `models.py`: the model definitions |
| `classDoc` | string | `resource.py`: the tag, as text for a class docstring |
| `clientClass` | string | `resource.py`: type of the sync client the resource takes |
| `asyncClientClass` | string | `resource.py`: type of the async client the async resource takes |
| `hasDropNone` | boolean | `resource.py`: whether the module defines `_drop_none` |
| `syncMethods` | list | `resource.py`: one item per method of the sync resource class; inside it `def`, `name`, `signature`, `returnType`, `hasDoc`, `doc` and `lines` apply |
| `asyncMethods` | list | `resource.py`: one item per method of the async resource class; the same items as `syncMethods` |
| `def` | string | `syncMethods` and `asyncMethods` sections: `def ` or `async def ` |
| `name` | string | `syncMethods` and `asyncMethods` sections: the method name |
| `signature` | string | `syncMethods` and `asyncMethods` sections: the parameter list |
| `returnType` | string | `syncMethods` and `asyncMethods` sections: the return type |
| `hasDoc` | boolean | `syncMethods` and `asyncMethods` sections: whether the method has a docstring |
| `doc` | string | `syncMethods` and `asyncMethods` sections: the docstring text |
| `lines` | list | `syncMethods` and `asyncMethods` sections: the method body lines; inside each, `text` applies |
| `generateTests` | boolean | `pyproject.toml`: whether the generated tests, their pytest extra and the pytest settings are included |
| `pytestRequirementLiteral` | string | `pyproject.toml`: the pytest requirement as a quoted string literal |
| `tests` | string | `test_resource.py`: the source of the module's test functions |
