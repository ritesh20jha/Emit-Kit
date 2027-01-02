#!/bin/sh
# GEN-12 toolchain image test. Needs a built image: IMAGE (default emitkit/toolchain:test).
# 1. Tools resolve as user 10001 with no network and a read-only rootfs: TypeScript, Python, Java,
#    Go 1.23, .NET 8, Kotlin 2.1, ktlint, and the offline Node modules for the mock server.
# 2. Go and .NET are locked offline (GOPROXY=off, NuGet source is only /opt/nuget/feed).
# 3. The baseline ruff config is active: UP-style code passes, correctness errors fail.
# 4. The real check.sh contract passes on TypeScript, Python, Java, Go, C# and Kotlin fixtures, all offline.
# 5. dotnet restore of a package the local feed lacks (Serilog 4.0.0) fails at once with NU1101 (no network lookup).
# 6. GEN-29: generated SDK tests run offline under the worker's real limits (--network none --read-only, 1 CPU,
#    1 GiB, 256 pids, tmpfs /work). Every check and test entry exits 0, all six test tools are present, and a failing
#    pytest test fails its entry with the test name in the output. RUNTIME=runsc runs section 6 under gVisor.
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

echo "== generated SDK tests: six runners pass offline under the worker's limits"
# put PATH: writes stdin to PATH, creating its directory. The fixtures mirror the generated layout (GEN-26..GEN-28).
put() { mkdir -p "$(dirname "$1")" && cat > "$1"; }
# py_sdk ROOT WANT: the python fixture under ROOT/src, asserting one() == WANT (WANT=2 is the failing case).
py_sdk() {
  put "$1/src/sdk/python/pyproject.toml" <<'EOF'
[project]
name = "emitkit-demo"
version = "0.1.0"
EOF
  put "$1/src/sdk/python/emitkit_demo/__init__.py" <<'EOF'
def one() -> int:
    return 1
EOF
  put "$1/src/sdk/python/tests/test_one.py" <<EOF
from emitkit_demo import one


def test_one() -> None:
    assert one() == $2
EOF
}
# run_worker DIR : runs check.sh on DIR/in.tar under the worker's real limits and prints report.json on stdout.
# The flags match the worker's DockerSandboxRunner: no capabilities, no new privileges.
# RUNTIME (optional) selects the container runtime, e.g. RUNTIME=runsc; the default is runc.
run_worker() {
  docker run --rm ${RUNTIME:+--runtime="$RUNTIME"} --network none --read-only --user 10001 \
    --cap-drop ALL --security-opt no-new-privileges \
    --tmpfs /work:rw,exec,size=512m,uid=10001 --cpus 1 --memory 1g --memory-swap 1g --pids-limit 256 \
    -v "$1:/input:ro" --entrypoint sh "$IMAGE" \
    -c 'cp /input/in.tar /work/in.tar && check.sh; rc=$?; cat /work/report.json 2>/dev/null; exit $rc'
}

GEN=$WORK/gen
mkdir -p "$GEN/stage"
put "$GEN/stage/src/sdk/typescript/package.json" <<'EOF'
{"type": "module"}
EOF
put "$GEN/stage/src/sdk/typescript/tsconfig.json" <<'EOF'
{
  "compilerOptions": {
    "target": "ES2022",
    "module": "NodeNext",
    "moduleResolution": "NodeNext",
    "strict": true,
    "noEmit": true
  },
  "include": ["."]
}
EOF
put "$GEN/stage/src/sdk/typescript/index.ts" <<'EOF'
export const one = 1;
EOF
put "$GEN/stage/src/sdk/typescript/test/one.test.ts" <<'EOF'
import { it, expect } from "vitest";
import { one } from "../index.js";

it("returns one", () => {
  expect(one).toBe(1);
});
EOF
py_sdk "$GEN/stage" 1
put "$GEN/stage/src/sdk/java/pom.xml" <<'EOF'
<project/>
EOF
put "$GEN/stage/src/sdk/java/src/main/java/demo/Foo.java" <<'EOF'
package demo;

public final class Foo {
  private Foo() {}

  public static int one() {
    return 1;
  }
}
EOF
put "$GEN/stage/src/sdk/java/src/test/java/demo/FooTest.java" <<'EOF'
package demo;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class FooTest {
  @Test
  void one() {
    assertEquals(1, Foo.one());
  }
}
EOF
put "$GEN/stage/src/sdk/go/go.mod" <<'EOF'
module example.com/demo

go 1.23
EOF
put "$GEN/stage/src/sdk/go/one.go" <<'EOF'
package demo

// One returns 1.
func One() int {
	return 1
}
EOF
put "$GEN/stage/src/sdk/go/one_test.go" <<'EOF'
package demo

import "testing"

func TestOne(t *testing.T) {
	if One() != 1 {
		t.Fatal("One() != 1")
	}
}
EOF
put "$GEN/stage/src/sdk/csharp/Demo.csproj" <<'EOF'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>enable</Nullable>
  </PropertyGroup>
  <ItemGroup>
    <Compile Remove="tests/**" />
  </ItemGroup>
</Project>
EOF
put "$GEN/stage/src/sdk/csharp/One.cs" <<'EOF'
namespace Demo;

public static class One
{
    public static int Value() => 1;
}
EOF
put "$GEN/stage/src/sdk/csharp/tests/X.Tests/X.Tests.csproj" <<'EOF'
<Project Sdk="Microsoft.NET.Sdk">
  <PropertyGroup>
    <TargetFramework>net8.0</TargetFramework>
    <Nullable>enable</Nullable>
    <IsPackable>false</IsPackable>
  </PropertyGroup>
  <ItemGroup>
    <PackageReference Include="Microsoft.NET.Test.Sdk" Version="17.14.1" />
    <PackageReference Include="xunit" Version="2.9.3" />
    <PackageReference Include="xunit.runner.visualstudio" Version="2.8.2" />
  </ItemGroup>
  <ItemGroup>
    <ProjectReference Include="../../Demo.csproj" />
  </ItemGroup>
</Project>
EOF
put "$GEN/stage/src/sdk/csharp/tests/X.Tests/OneTests.cs" <<'EOF'
using Demo;
using Xunit;

public class OneTests
{
    [Fact]
    public void ReturnsOne() => Assert.Equal(1, One.Value());
}
EOF
put "$GEN/stage/src/sdk/kotlin/build.gradle.kts" <<'EOF'
plugins { kotlin("jvm") version "2.1.0" }
EOF
put "$GEN/stage/src/sdk/kotlin/src/main/kotlin/demo/Demo.kt" <<'EOF'
package demo

fun one(): Int = 1
EOF
put "$GEN/stage/src/sdk/kotlin/src/test/kotlin/demo/DemoTest.kt" <<'EOF'
package demo

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.headersOf
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class DemoTest {
    @Test
    fun mockEngineServesTheBody() = runBlocking {
        val client = HttpClient(MockEngine { respond("one", headers = headersOf("Content-Type", "text/plain")) })
        assertEquals("one", client.get("http://localhost/").bodyAsText())
        assertEquals(1, one())
    }
}
EOF
printf 'typescript\npython\njava\ngo\ncsharp\nkotlin\n' > "$GEN/stage/languages.txt"
printf 'typescript\npython\njava\ngo\ncsharp\nkotlin\n' > "$GEN/stage/tests.txt"
tar -cf "$GEN/in.tar" -C "$GEN/stage" src languages.txt tests.txt
chmod -R a+rX "$GEN"

start=$(date +%s)
rc=0
out=$(run_worker "$GEN") || rc=$?
echo "run took $(( $(date +%s) - start ))s (check.sh exit $rc)"
want='["vitest","pytest","junit","go test","dotnet test","kotlin test"]'
if ! printf '%s' "$out" | jq -e --argjson want "$want" '
      . as $r
      | (.results | length > 0) and all(.results[]; .exitCode == 0)
      and all($want[]; . as $t | any($r.results[]; .tool == $t))' >/dev/null || [ "$rc" -ne 0 ]; then
  printf '%s\n' "$out" | jq . >&2 2>/dev/null || printf '%s\n' "$out" >&2
  echo "FAIL: not every generated-test check and test entry exited 0, or a test tool is missing (check.sh exit $rc)" >&2
  exit 1
fi
# dotnet test must run the xUnit test (a project with no tests exits 0 unless TreatNoTestsAsError is set), and go test
# must not report that it ran nothing.
if ! printf '%s' "$out" | jq -e '
      ([.results[] | select(.tool == "dotnet test") | .output | test("Passed:\\s+1,")] == [true])
      and ([.results[] | select(.tool == "go test") | .output | (contains("[no tests to run]") or contains("no test files"))] == [false])' >/dev/null; then
  printf '%s\n' "$out" | jq . >&2 2>/dev/null || printf '%s\n' "$out" >&2
  echo "FAIL: dotnet test did not pass one test, or go test ran no tests" >&2
  exit 1
fi
printf '%s' "$out" | jq -r '.results[] | "\(.tool) \(.dir) exit=\(.exitCode)"'

echo "== a failing generated pytest test fails its entry with the test name in the output"
mkdir -p "$WORK/fail/stage"
py_sdk "$WORK/fail/stage" 2
printf 'python\n' > "$WORK/fail/stage/languages.txt"
printf 'python\n' > "$WORK/fail/stage/tests.txt"
tar -cf "$WORK/fail/in.tar" -C "$WORK/fail/stage" src languages.txt tests.txt
chmod -R a+rX "$WORK/fail"
rc=0
out=$(run_worker "$WORK/fail") || rc=$?
if ! printf '%s' "$out" | jq -e '
      ([.results[] | select(.tool == "pytest")] | length == 1 and .[0].exitCode == 1 and (.[0].output | contains("::test_one")))
      and all(.results[] | select(.tool != "pytest"); .exitCode == 0)' >/dev/null || [ "$rc" -ne 0 ]; then
  printf '%s\n' "$out" | jq . >&2 2>/dev/null || printf '%s\n' "$out" >&2
  echo "FAIL: the failing pytest test did not fail its entry (check.sh exit $rc)" >&2
  exit 1
fi
printf '%s' "$out" | jq -r '.results[] | "\(.tool) \(.dir) exit=\(.exitCode)"'

echo "== dotnet restore never reaches for the network"
mkdir -p "$WORK/nuget-neg" && chmod 777 "$WORK/nuget-neg"
# Serilog 4.0.0 is not in the feed: Microsoft.NET.Test.Sdk pulls Newtonsoft.Json into it, so that package would restore.
printf '<Project Sdk="Microsoft.NET.Sdk"><PropertyGroup><TargetFramework>net8.0</TargetFramework></PropertyGroup><ItemGroup><PackageReference Include="Serilog" Version="4.0.0" /></ItemGroup></Project>\n' > "$WORK/nuget-neg/Neg.csproj"
out=$(docker run --rm --network none --read-only --user 10001 -v "$WORK/nuget-neg:/w" --tmpfs /tmp --entrypoint sh "$IMAGE" \
  -c 'cd /w && NUGET_PACKAGES=/tmp/nuget DOTNET_CLI_HOME=/tmp/dotnet XDG_RUNTIME_DIR=/tmp timeout 60 dotnet restore --configfile /opt/nuget/nuget.config' 2>&1) && {
  echo "FAIL: restore of a missing package succeeded" >&2; exit 1; }
echo "$out" | grep -q NU1101 || { echo "$out" >&2; echo "FAIL: expected NU1101 from the local feed" >&2; exit 1; }
echo "PASS"
