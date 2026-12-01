#!/bin/sh
# GEN-12 toolchain image test. Needs a built image: IMAGE (default emitkit/toolchain:test).
# 1. Tools resolve as user 10001 with no network and a read-only rootfs: TypeScript, Python, Java,
#    Go 1.23, .NET 8, Kotlin 2.1, ktlint, and the offline Node modules for the mock server.
# 2. Go and .NET are locked offline (GOPROXY=off, NuGet source is only /opt/nuget/feed).
# 3. The baseline ruff config is active: UP-style code passes, correctness errors fail.
# 4. The real check.sh contract passes on TypeScript, Python, Java, Go, C# and Kotlin fixtures, all offline.
# 5. dotnet restore of a package the local feed lacks fails at once with NU1101 (no network lookup).
set -eu

IMAGE=${IMAGE:-emitkit/toolchain:test}
WORK=$(mktemp -d) || exit 1
trap 'docker run --rm --user 0 -v "$WORK:/w" --entrypoint sh "$IMAGE" -c "rm -rf /w/* /w/.[!.]*" >/dev/null 2>&1; rm -rf "$WORK"' EXIT

run() {
  docker run --rm --network none --read-only --entrypoint sh "$IMAGE" -c "$1"
}

echo "== tools"
run 'tsc -v && ruff --version && javac -version && prettier --version && google-java-format --version >/dev/null 2>&1 && python -c "import httpx, pydantic" && node -e "require(\"commander\"); require(\"@modelcontextprotocol/sdk/server/mcp.js\")" && go version && dotnet --list-sdks | grep -q "^8\." && kotlinc -version 2>&1 | grep -q "2\.1\.0" && ktlint --version && ls /opt/kotlin/lib/kotlinx-serialization-compiler-plugin.jar && ldd /opt/dotnet/dotnet | grep -v "not found" >/dev/null && ! ldd /opt/dotnet/dotnet | grep -q "not found" && id -u' | tail -1 | grep -qx 10001

echo "== offline node modules for the mock server"
run 'cd /work && node --input-type=module -e "await import(\"hono\"); await import(\"@hono/node-server\"); await import(\"ajv\"); await import(\"ajv-formats\")"'

echo "== go build cache seed is baked into the image"
run 'test -d /opt/go-cache && test -n "$(ls -A /opt/go-cache)"'

echo "== go and dotnet are locked offline"
# dotnet writes its first-run state under DOTNET_CLI_HOME and XDG_RUNTIME_DIR, and /work is read-only in this run, so both point at a tmpfs /tmp.
docker run --rm --network none --read-only --tmpfs /tmp -e DOTNET_CLI_HOME=/tmp -e XDG_RUNTIME_DIR=/tmp --entrypoint sh "$IMAGE" \
  -c 'test "$(go env GOPROXY)" = off && dotnet nuget list source --configfile /opt/nuget/nuget.config | grep -q emitkit-offline && ! dotnet nuget list source --configfile /opt/nuget/nuget.config | grep -qi nuget.org && test -d /opt/nuget/feed'

echo "== no package managers in the final image"
if run 'command -v npm || command -v pip || command -v apt-get || command -v dpkg' >/dev/null 2>&1; then
  echo "package manager still present" >&2
  exit 1
fi

echo "== baseline ruff config is active"
mkdir -p "$WORK/lint"
printf 'from typing import Optional\n\nx: Optional[int] = None\n' > "$WORK/lint/ok.py"
printf 'import os\n\ny = undefined_name\n' > "$WORK/lint/bad.py"
chmod 755 "$WORK/lint"
docker run --rm --network none --read-only --user 10001 -v "$WORK/lint:/w" --entrypoint sh "$IMAGE" \
  -c 'cd /w && ruff check --no-cache ok.py && ! ruff check --no-cache bad.py' || {
  echo "FAIL: baseline ruff config not active (ok.py must pass; bad.py must fail)" >&2
  exit 1
}

echo "== check.sh contract with fixtures"
mkdir -p "$WORK/stage/src/ts" "$WORK/stage/src/py" "$WORK/stage/src/java"
mkdir -p "$WORK/stage/src/go" "$WORK/stage/src/cs" "$WORK/stage/src/kt/src/main/kotlin/demo"
cat > "$WORK/stage/src/ts/package.json" <<'EOF'
{"type": "module"}
EOF
cat > "$WORK/stage/src/ts/tsconfig.json" <<'EOF'
{
  "compilerOptions": {
    "target": "ES2022",
    "lib": ["ES2022", "DOM"],
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "strict": true
  },
  "include": ["."]
}
EOF
cat > "$WORK/stage/src/ts/index.ts" <<'EOF'
import { Command } from "commander";
import { Server } from "@modelcontextprotocol/sdk/server/index.js";

const program = new Command();
program.name("demo");
export const server: typeof Server = Server;
export const name: string = program.name() + process.argv.length;
EOF
cat >> "$WORK/stage/src/ts/index.ts" <<'EOF'
import { Hono } from "hono";
import { serve } from "@hono/node-server";
import AjvModule from "ajv";
import addFormatsModule from "ajv-formats";

const Ajv = AjvModule.default;
const ajv = new Ajv({ allErrors: true, strict: false });
addFormatsModule.default(ajv);
export const app = new Hono();
export const start: typeof serve = serve;
export const valid: boolean = ajv.validate({ type: "string", format: "uuid" }, "x");
EOF
printf '[project]\nname = "demo"\nversion = "0.1.0"\n' > "$WORK/stage/src/py/pyproject.toml"
cat > "$WORK/stage/src/py/main.py" <<'EOF'
import httpx
from pydantic import BaseModel


class Item(BaseModel):
    name: str


print(httpx.__version__, Item(name="x"))
EOF
cat > "$WORK/stage/src/java/Foo.java" <<'EOF'
package demo;

import com.fasterxml.jackson.databind.ObjectMapper;

public class Foo {
    static final ObjectMapper MAPPER = new ObjectMapper();
}
EOF
echo '<project/>' > "$WORK/stage/src/java/pom.xml"
printf 'module example.com/demo\n\ngo 1.23\n' > "$WORK/stage/src/go/go.mod"
printf 'package demo\n\nimport (\n\t"context"\n\t"net/http"\n)\n\nfunc Get(ctx context.Context) (*http.Request, error) {\n\treturn http.NewRequestWithContext(ctx, http.MethodGet, "http://x", nil)\n}\n' > "$WORK/stage/src/go/client.go"
cat > "$WORK/stage/src/cs/Demo.csproj" <<'EOF'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>enable</Nullable>
  </PropertyGroup>
</Project>
EOF
cat > "$WORK/stage/src/cs/Pet.cs" <<'EOF'
using System.Text.Json;

namespace Demo;

public sealed record Pet(string Name)
{
    public static string Encode(Pet pet) => JsonSerializer.Serialize(pet);
}
EOF
printf 'plugins { kotlin("jvm") version "2.1.0" }\n' > "$WORK/stage/src/kt/build.gradle.kts"
cat > "$WORK/stage/src/kt/src/main/kotlin/demo/Demo.kt" <<'EOF'
package demo

import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Pet(
    val name: String,
)

fun client(): HttpClient =
    HttpClient(CIO) {
        install(ContentNegotiation) { json(Json) }
    }

fun encode(pet: Pet): String = Json.encodeToString(Pet.serializer(), pet)
EOF
printf 'typescript\npython\njava\ngo\ncsharp\nkotlin\n' > "$WORK/stage/languages.txt"
tar -cf "$WORK/in.tar" -C "$WORK/stage" src languages.txt
rm -rf "$WORK/stage"
chmod 777 "$WORK"

docker run --rm --network none --read-only --user 10001 -v "$WORK:/work" "$IMAGE"

jq -e '(.results | length == 13) and all(.results[]; .exitCode == 0)' "$WORK/report.json" >/dev/null || {
  jq . "$WORK/report.json" >&2
  echo "FAIL: not every tool exited 0" >&2
  exit 1
}
jq -r '.results[] | "\(.tool) \(.dir) exit=\(.exitCode)"' "$WORK/report.json"

echo "== dotnet restore never reaches for the network"
mkdir -p "$WORK/nuget-neg" && chmod 777 "$WORK/nuget-neg"
printf '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup><ItemGroup><PackageReference Include="Newtonsoft.Json" Version="13.0.3" /></ItemGroup></Project>\n' > "$WORK/nuget-neg/Neg.csproj"
out=$(docker run --rm --network none --read-only --user 10001 -v "$WORK/nuget-neg:/w" --tmpfs /tmp --entrypoint sh "$IMAGE" \
  -c 'cd /w && NUGET_PACKAGES=/tmp/nuget DOTNET_CLI_HOME=/tmp/dotnet XDG_RUNTIME_DIR=/tmp timeout 60 dotnet restore --configfile /opt/nuget/nuget.config' 2>&1) && {
  echo "FAIL: restore of a missing package succeeded" >&2; exit 1; }
echo "$out" | grep -q NU1101 || { echo "$out" >&2; echo "FAIL: expected NU1101 from the empty local feed" >&2; exit 1; }
echo "PASS"
