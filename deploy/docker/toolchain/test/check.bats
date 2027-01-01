#!/usr/bin/env bats
# Contract tests for deploy/docker/toolchain/check.sh (SBX-02). Tools are stubs from test/stubs.

setup() {
  TOOLCHAIN=$(cd "$BATS_TEST_DIRNAME/.." && pwd)
  CHECK=$TOOLCHAIN/check.sh
  export WORK_DIR=$BATS_TEST_TMPDIR/work
  export VENDOR_DIR=$BATS_TEST_TMPDIR/vendor
  export KOTLIN_HOME=$BATS_TEST_TMPDIR/kotlin
  mkdir -p "$WORK_DIR" "$VENDOR_DIR"
  PATH=$TOOLCHAIN/test/stubs:$PATH
  export PATH
}

# pack_input LANG... : writes languages.txt, and tests.txt when TEST_LANGS is set, then packs src and them into in.tar.
pack_input() {
  local stage=$BATS_TEST_TMPDIR/stage files="src languages.txt"
  printf '%s\n' "$@" > "$stage/languages.txt"
  if [ -n "${TEST_LANGS:-}" ]; then
    printf '%s\n' $TEST_LANGS > "$stage/tests.txt"
    files="$files tests.txt"
  fi
  tar -cf "$WORK_DIR/in.tar" -C "$stage" $files
}

# make_input LANG... : packs a fixture src tree and languages.txt into $WORK_DIR/in.tar.
# DROP=<path under src> removes one fixture file first.
make_input() {
  local stage=$BATS_TEST_TMPDIR/stage
  rm -rf "$stage"
  mkdir -p "$stage/src/sdk/typescript" "$stage/src/sdk/python" "$stage/src/sdk/java"
  echo '{}' > "$stage/src/sdk/typescript/tsconfig.json"
  echo 'export const a = 1;' > "$stage/src/sdk/typescript/index.ts"
  echo '[project]' > "$stage/src/sdk/python/pyproject.toml"
  echo 'x = 1' > "$stage/src/sdk/python/main.py"
  echo '<project/>' > "$stage/src/sdk/java/pom.xml"
  echo 'class Foo {}' > "$stage/src/sdk/java/Foo.java"
  [ -z "${DROP:-}" ] || rm -f "$stage/src/$DROP"
  pack_input "$@"
}

# run_check LANG... : builds the input for those languages and runs check.sh.
run_check() {
  make_input "$@"
  run "$CHECK"
}

assert_status() { [ "$status" -eq "$1" ]; }
tool_exit() { jq -r --arg t "$1" '.results[] | select(.tool == $t) | .exitCode' "$WORK_DIR/report.json"; }
tool_output() { jq -j --arg t "$1" '.results[] | select(.tool == $t) | .output' "$WORK_DIR/report.json"; }
assert_tool_exit() { [ "$(tool_exit "$1")" = "$2" ]; }
assert_report_all_zero() { jq -e '.results | length == 6 and all(.exitCode == 0)' "$WORK_DIR/report.json" >/dev/null; }
# assert_only_entry TOOL OUTPUT : the report holds exactly one failed entry, for dir ".", with OUTPUT.
assert_only_entry() {
  jq -e --arg t "$1" --arg o "$2" '.results == [{tool: $t, dir: ".", exitCode: 1, output: $o}]' "$WORK_DIR/report.json" >/dev/null
}
# block TOOL : prints the argv logged by the TOOL stub, one arg per line, without its --- separator.
block() { awk -v t="$1" '$0 == t { on = 1; next } $0 == "---" { on = 0 } on' "$STUB_LOG"; }
# calls : prints each logged stub call on one line, argv[0] first and the args joined by spaces, in call order.
calls() {
  awk '$0 == "---" { print line; line = ""; next } { if (line == "") line = $0; else line = line " " $0 }' "$STUB_LOG"
}

# make_v2_input LANG... : one Go, one C#, one Kotlin project and a Java SDK dir that also has build.gradle.kts.
make_v2_input() {
  local stage=$BATS_TEST_TMPDIR/stage
  rm -rf "$stage"
  mkdir -p "$stage/src/sdk/go" "$stage/src/sdk/csharp" "$stage/src/sdk/kotlin/src/main/kotlin" "$stage/src/sdk/java"
  echo 'module demo' > "$stage/src/sdk/go/go.mod"
  echo '<Project/>' > "$stage/src/sdk/csharp/Demo.csproj"
  echo 'plugins {}' > "$stage/src/sdk/kotlin/build.gradle.kts"
  echo 'fun a() = 1' > "$stage/src/sdk/kotlin/src/main/kotlin/A.kt"
  echo 'plugins {}' > "$stage/src/sdk/java/build.gradle.kts"
  echo 'class Foo {}' > "$stage/src/sdk/java/Foo.java"
  pack_input "$@"
}

# make_full_input LANG... : the make_v2_input projects plus one generated test tree per language, packed with
# languages.txt. TEST_LANGS selects which of them tests.txt names.
make_full_input() {
  local stage=$BATS_TEST_TMPDIR/stage
  rm -rf "$stage"
  mkdir -p "$stage/src/sdk/typescript/test" "$stage/src/sdk/python/tests" "$stage/src/sdk/java/src/test/java" \
    "$stage/src/sdk/go/sub" "$stage/src/sdk/gomod2" "$stage/src/sdk/csharp/tests/Demo.Tests" "$stage/src/sdk/csharp/cli/bin" \
    "$stage/src/sdk/kotlin/src/main/kotlin" "$stage/src/sdk/kotlin/src/test/kotlin"
  echo '{}' > "$stage/src/sdk/typescript/tsconfig.json"
  echo 'export const a = 1;' > "$stage/src/sdk/typescript/index.ts"
  echo 'test("a", () => {});' > "$stage/src/sdk/typescript/test/x.test.ts"
  echo '[project]' > "$stage/src/sdk/python/pyproject.toml"
  echo 'x = 1' > "$stage/src/sdk/python/main.py"
  echo 'def test_x(): pass' > "$stage/src/sdk/python/tests/test_x.py"
  echo '<project/>' > "$stage/src/sdk/java/pom.xml"
  echo 'class Foo {}' > "$stage/src/sdk/java/Foo.java"
  echo 'class FooTest {}' > "$stage/src/sdk/java/src/test/java/FooTest.java"
  echo 'module demo' > "$stage/src/sdk/go/go.mod"
  echo 'package sub' > "$stage/src/sdk/go/sub/x_test.go"
  echo 'module demo2' > "$stage/src/sdk/gomod2/go.mod"
  echo '<Project/>' > "$stage/src/sdk/csharp/Demo.csproj"
  echo '<Project/>' > "$stage/src/sdk/csharp/tests/Demo.Tests/Demo.Tests.csproj"
  echo x > "$stage/src/sdk/csharp/cli/bin/x"
  echo 'plugins {}' > "$stage/src/sdk/kotlin/build.gradle.kts"
  echo 'fun a() = 1' > "$stage/src/sdk/kotlin/src/main/kotlin/A.kt"
  echo 'class ATest' > "$stage/src/sdk/kotlin/src/test/kotlin/ATest.kt"
  pack_input "$@"
}

# run_full LANG... : make_full_input, then check.sh.
run_full() {
  make_full_input "$@"
  run "$CHECK"
}

# run_v2 LANG... : make_v2_input, then check.sh.
run_v2() {
  make_v2_input "$@"
  run "$CHECK"
}

# bin_outputs_outside_cli : succeeds when out.tar holds no bin/ or obj/ entry except under src/sdk/csharp/cli/bin/.
bin_outputs_outside_cli() {
  [ -z "$(tar -tf "$WORK_DIR/out.tar" | grep -E '(^|/)(bin|obj)(/|$)' | grep -v '^src/sdk/csharp/cli/bin/')" ]
}

@test "all tools pass → report has zero exit codes" {
  run_check typescript python java
  assert_status 0
  assert_report_all_zero
  jq -e '.results[] | select(.tool == "tsc") | .dir == "sdk/typescript"' "$WORK_DIR/report.json" >/dev/null
}

@test "tsc fails → report records tsc exit 2, script exits 0" {
  STUB_TSC_EXIT=2 run_check typescript
  assert_status 0
  assert_tool_exit tsc 2
}

@test "missing in.tar → script exits 64" {
  run "$CHECK"
  assert_status 64
}

@test "unknown language line → script exits 64" {
  run_check typescript cobol
  assert_status 64
}

@test "output capped at 64KB" {
  STUB_TSC_BYTES=100000 run_check typescript
  assert_status 0
  [ "$(tool_output tsc | wc -c)" -eq 65536 ]
}

@test "huge tool output still capped at 64KB" {
  STUB_TSC_BYTES=5000000 run_check typescript
  assert_status 0
  [ "$(tool_output tsc | wc -c)" -eq 65536 ]
}

@test "tool output is JSON-escaped" {
  STUB_TSC_OUTPUT='say "hi"\\ path\nline2\ttab' run_check typescript
  assert_status 0
  jq -e . "$WORK_DIR/report.json" >/dev/null
  [ "$(tool_output tsc)" = "$(printf 'say "hi"\\ path\nline2\ttab')" ]
}

@test "formatted files land in out.tar" {
  run_check typescript python java
  assert_status 0
  tar -xOf "$WORK_DIR/out.tar" src/sdk/typescript/index.ts | grep -q formatted-by-stub
  tar -xOf "$WORK_DIR/out.tar" src/sdk/python/main.py | grep -q formatted-by-stub
  tar -xOf "$WORK_DIR/out.tar" src/sdk/java/Foo.java | grep -q formatted-by-stub
}

@test "file args start with ./ and javac gets -d and the quoted classpath" {
  local stage=$BATS_TEST_TMPDIR/stage
  mkdir -p "$stage/src/sdk/java"
  echo '<project/>' > "$stage/src/sdk/java/pom.xml"
  : > "$stage/src/sdk/java/-x.java"
  : > "$stage/src/sdk/java/@x.java"
  echo 'class Ok {}' > "$stage/src/sdk/java/Ok.java"
  echo java > "$stage/languages.txt"
  tar -cf "$WORK_DIR/in.tar" -C "$stage" src languages.txt
  touch "$VENDOR_DIR/a.jar"
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  run "$CHECK"
  assert_status 0
  [ "$(grep -h '\.java$' "$STUB_LOG" | grep -vc '^\./')" -eq 0 ]
  block google-java-format | grep -Fxq -- ./sdk/java/-x.java
  block google-java-format | grep -Fxq -- ./sdk/java/@x.java
  block javac | grep -Fxq -- ./-x.java
  [ "$(block javac | sed -n 1,4p)" = "$(printf '%s\n' -d "$WORK_DIR/classes" -cp "$VENDOR_DIR/*")" ]
}

@test "two SDK dirs with pom.xml → two javac entries with their dirs" {
  local stage=$BATS_TEST_TMPDIR/stage
  mkdir -p "$stage/src/sdk/java" "$stage/src/sdk/java2"
  for d in java java2; do
    echo '<project/>' > "$stage/src/sdk/$d/pom.xml"
    echo 'class A {}' > "$stage/src/sdk/$d/A.java"
  done
  echo java > "$stage/languages.txt"
  tar -cf "$WORK_DIR/in.tar" -C "$stage" src languages.txt
  run "$CHECK"
  assert_status 0
  jq -e '[.results[] | select(.tool == "javac") | .dir] == ["sdk/java", "sdk/java2"]' "$WORK_DIR/report.json" >/dev/null
}

@test "typescript without tsconfig.json → failed tsc entry, script exits 0" {
  DROP=sdk/typescript/tsconfig.json run_check typescript
  assert_status 0
  assert_only_entry tsc "typescript requested but no tsconfig.json under src/"
}

@test "python without pyproject.toml → failed ruff check entry, script exits 0" {
  DROP=sdk/python/pyproject.toml run_check python
  assert_status 0
  assert_only_entry "ruff check" "python requested but no pyproject.toml under src/"
}

@test "java without .java files → failed javac entry, script exits 0" {
  DROP=sdk/java/Foo.java run_check java
  assert_status 0
  assert_only_entry javac "java requested but no .java files under src/"
}

@test "scratch dir goes in WORK_DIR when TMPDIR is not writable" {
  local ro=$BATS_TEST_TMPDIR/ro
  mkdir "$ro" && chmod 555 "$ro"
  (: > "$ro/probe") 2>/dev/null && return 1
  TMPDIR=$ro run_check typescript
  assert_status 0
  [ -f "$WORK_DIR/report.json" ]
  set -- "$WORK_DIR"/.check.*
  [ ! -e "$1" ]
}

@test "ruff cache stays out of out.tar" {
  run_check python
  assert_status 0
  [ "$(tar -tf "$WORK_DIR/out.tar" | grep -c ruff_cache)" -eq 0 ]
}

@test "go, csharp and kotlin → seven entries in contract order" {
  make_v2_input go csharp kotlin
  run "$CHECK"
  assert_status 0
  jq -e '[.results[] | "\(.tool) \(.dir)"] == ["gofmt sdk/go", "go vet sdk/go", "dotnet restore sdk/csharp", "dotnet format sdk/csharp", "dotnet build sdk/csharp", "ktlint sdk/kotlin", "kotlinc sdk/kotlin"]' "$WORK_DIR/report.json" >/dev/null
}

@test "kotlin skips a build.gradle.kts dir with no .kt files" {
  make_v2_input kotlin
  run "$CHECK"
  assert_status 0
  [ "$(jq '[.results[] | select(.dir == "sdk/kotlin")] | length' "$WORK_DIR/report.json")" -eq 2 ]
  [ "$(jq '[.results[] | select(.dir == "sdk/java")] | length' "$WORK_DIR/report.json")" -eq 0 ]
}

@test "kotlinc gets the plugin, -d and every vendored jar joined by colons" {
  mkdir -p "$VENDOR_DIR/kotlin" && touch "$VENDOR_DIR/kotlin/b.jar" "$VENDOR_DIR/kotlin/a.jar"
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  make_v2_input kotlin
  run "$CHECK"
  block kotlinc | grep -Fxq -- "-d"
  block kotlinc | grep -Fxq -- "$WORK_DIR/classes/kotlin"
  block kotlinc | grep -Fxq -- "$VENDOR_DIR/kotlin/a.jar:$VENDOR_DIR/kotlin/b.jar"
  block kotlinc | grep -q -- '^-Xplugin=.*kotlinx-serialization-compiler-plugin\.jar$'
}

@test "dotnet restore uses only the offline config" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  make_v2_input csharp
  run "$CHECK"
  block dotnet | grep -Fxq -- "--configfile"
  block dotnet | grep -Fxq -- "/opt/nuget/nuget.config"
}

@test "go without go.mod → failed go vet entry" {
  make_v2_input go; rm -f "$BATS_TEST_TMPDIR/stage/src/sdk/go/go.mod"
  tar -cf "$WORK_DIR/in.tar" -C "$BATS_TEST_TMPDIR/stage" src languages.txt
  run "$CHECK"
  assert_only_entry "go vet" "go requested but no go.mod under src/"
}

@test "kotlin without .kt files → failed kotlinc entry" {
  make_v2_input kotlin; rm -f "$BATS_TEST_TMPDIR/stage/src/sdk/kotlin/src/main/kotlin/A.kt"
  tar -cf "$WORK_DIR/in.tar" -C "$BATS_TEST_TMPDIR/stage" src languages.txt
  run "$CHECK"
  assert_only_entry kotlinc "kotlin requested but no build.gradle.kts with .kt files under src/"
}

@test "kotlinc classpath adds the JUnit console jar when it is vendored" {
  mkdir -p "$VENDOR_DIR/kotlin" && touch "$VENDOR_DIR/kotlin/b.jar" "$VENDOR_DIR/kotlin/a.jar"
  touch "$VENDOR_DIR/junit-platform-console-standalone-1.13.4.jar"
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  run_v2 kotlin
  assert_status 0
  block kotlinc | grep -Fxq -- "$VENDOR_DIR/kotlin/a.jar:$VENDOR_DIR/kotlin/b.jar:$VENDOR_DIR/junit-platform-console-standalone-1.13.4.jar"
}

@test "typescript test dir → failed vitest entry, script exits 0" {
  STUB_VITEST_EXIT=1 STUB_VITEST_OUTPUT='FAIL x.test.ts\n' TEST_LANGS=typescript run_full typescript
  assert_status 0
  jq -e '[.results[] | select(.tool == "vitest") | {tool, dir, exitCode}] == [{tool: "vitest", dir: "sdk/typescript", exitCode: 1}]' "$WORK_DIR/report.json" >/dev/null
  tool_output vitest | grep -Fq 'FAIL x.test.ts'
}

@test "vitest runs with one fork, one process and argv vitest run --no-color --reporter=dot --no-isolate" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log STUB_VITEST_ENV=$BATS_TEST_TMPDIR/vitest.env
  TEST_LANGS=typescript run_full typescript
  assert_status 0
  [ "$(calls | grep '^vitest ')" = "vitest run --no-color --reporter=dot --no-isolate" ]
  grep -Fxq VITEST_MAX_FORKS=1 "$STUB_VITEST_ENV"
  grep -Fxq VITEST_MIN_FORKS=1 "$STUB_VITEST_ENV"
  # the stub wrote its cache; the test phase removes it, and out.tar never holds it
  [ ! -e "$WORK_DIR/src/sdk/typescript/node_modules/.vite" ]
  [ "$(tar -tf "$WORK_DIR/out.tar" | grep -c 'node_modules/.vite')" -eq 0 ]
}

@test "typescript tests requested but no test/ dir → failed vitest entry" {
  TEST_LANGS=typescript run_check typescript
  assert_status 0
  jq -e '[.results[] | select(.tool == "vitest")] == [{tool: "vitest", dir: ".", exitCode: 1, output: "typescript tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "no tests.txt → no test tool runs or is recorded" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  run_full typescript python java go csharp kotlin
  assert_status 0
  [ "$(calls | grep -Ec '^(vitest|python|java|dotnet test|go test) ')" -eq 0 ]
  jq -e '[.results[].tool | select(. == "vitest" or . == "pytest" or . == "junit" or . == "go test" or . == "dotnet test" or . == "kotlin test")] == []' "$WORK_DIR/report.json" >/dev/null
}

@test "python tests requested but no tests/ dir → one failed pytest entry" {
  TEST_LANGS=python run_check python
  assert_status 0
  jq -e '[.results[] | select(.tool == "pytest")] == [{tool: "pytest", dir: ".", exitCode: 1, output: "python tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "pytest runs in the pyproject dir, PYTHONDONTWRITEBYTECODE=1 reaches it, and its cache is removed" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log STUB_PYTHON_ENV=$BATS_TEST_TMPDIR/python.env
  unset PYTHONDONTWRITEBYTECODE # a host that exports it must not make the env assertion pass
  TEST_LANGS=python run_full python
  assert_status 0
  [ "$(calls | grep '^python ')" = "python -m pytest -q -p no:cacheprovider --tb=short" ]
  grep -Fxq PYTHONDONTWRITEBYTECODE=1 "$STUB_PYTHON_ENV"
  jq -e '[.results[] | select(.tool == "pytest") | {dir, exitCode}] == [{dir: "sdk/python", exitCode: 0}]' "$WORK_DIR/report.json" >/dev/null
  [ ! -e "$WORK_DIR/src/sdk/python/.pytest_cache" ]
  [ "$(tar -tf "$WORK_DIR/out.tar" | grep -c pytest_cache)" -eq 0 ]
}

@test "java tests run the JUnit console over the compiled classes" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  TEST_LANGS=java run_full java
  assert_status 0
  [ "$(calls | grep '^java ')" = "java -cp $WORK_DIR/classes:$VENDOR_DIR/* org.junit.platform.console.ConsoleLauncher execute --scan-class-path $WORK_DIR/classes --exclude-package kotlin --fail-if-no-tests --disable-banner --disable-ansi-colors --details=summary" ]
  jq -e '[.results[] | select(.tool == "junit") | {dir, exitCode}] == [{dir: ".", exitCode: 0}]' "$WORK_DIR/report.json" >/dev/null
}

@test "java tests requested but no src/test .java → failed junit entry" {
  TEST_LANGS=java run_check java
  assert_status 0
  jq -e '[.results[] | select(.tool == "junit")] == [{tool: "junit", dir: ".", exitCode: 1, output: "java tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "kotlin tests run the JUnit console over classes/kotlin with the stdlib" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  TEST_LANGS=kotlin run_full kotlin
  assert_status 0
  [ "$(calls | grep '^java ')" = "java -cp $WORK_DIR/classes/kotlin:$VENDOR_DIR/kotlin/*:$VENDOR_DIR/*:$KOTLIN_HOME/lib/kotlin-stdlib.jar org.junit.platform.console.ConsoleLauncher execute --scan-class-path $WORK_DIR/classes/kotlin --fail-if-no-tests --disable-banner --disable-ansi-colors --details=summary" ]
  jq -e '[.results[] | select(.tool == "kotlin test") | {dir, exitCode}] == [{dir: ".", exitCode: 0}]' "$WORK_DIR/report.json" >/dev/null
}

@test "kotlin tests requested but no src/test .kt → failed kotlin test entry" {
  TEST_LANGS=kotlin run_v2 kotlin
  assert_status 0
  jq -e '[.results[] | select(.tool == "kotlin test")] == [{tool: "kotlin test", dir: ".", exitCode: 1, output: "kotlin tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "csharp tests run dotnet test --no-restore in the tests project" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  TEST_LANGS=csharp run_full csharp
  assert_status 0
  [ "$(calls | grep '^dotnet test ')" = "dotnet test --no-restore -nologo -m:1 -nodeReuse:false -p:UseSharedCompilation=false -- RunConfiguration.TreatNoTestsAsError=true" ]
  jq -e '[.results[] | select(.tool == "dotnet test") | {dir, exitCode}] == [{dir: "sdk/csharp/tests/Demo.Tests", exitCode: 0}]' "$WORK_DIR/report.json" >/dev/null
}

@test "csharp tests requested but no tests/ project → failed dotnet test entry" {
  TEST_LANGS=csharp run_v2 csharp
  assert_status 0
  jq -e '[.results[] | select(.tool == "dotnet test")] == [{tool: "dotnet test", dir: ".", exitCode: 1, output: "csharp tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "csharp tests: bin and obj of every csproj stay out of out.tar, cli/bin stays; the test phase frees them" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log STUB_DOTNET_MAKE_OUTPUT=1 STUB_DOTNET_TEST_STATE=$BATS_TEST_TMPDIR/dotnet.state
  TEST_LANGS=csharp run_full csharp
  assert_status 0
  calls | grep -q '^dotnet test '
  # the tests still see the build output and the .NET env that the check phase set up
  grep -Fxq assets=yes "$STUB_DOTNET_TEST_STATE"
  grep -Eq "^NUGET_PACKAGES=$WORK_DIR/\.check\.[A-Za-z0-9]+/nuget\$" "$STUB_DOTNET_TEST_STATE"
  grep -Eq "^DOTNET_CLI_HOME=$WORK_DIR/\.check\.[A-Za-z0-9]+/dotnet\$" "$STUB_DOTNET_TEST_STATE"
  grep -Eq "^XDG_RUNTIME_DIR=$WORK_DIR/\.check\.[A-Za-z0-9]+/xdg\$" "$STUB_DOTNET_TEST_STATE"
  tar -tf "$WORK_DIR/out.tar" | grep -Fxq src/sdk/csharp/cli/bin/x
  bin_outputs_outside_cli
  [ ! -e "$WORK_DIR/src/sdk/csharp/bin" ]
  [ ! -e "$WORK_DIR/src/sdk/csharp/obj" ]
  [ ! -e "$WORK_DIR/src/sdk/csharp/tests/Demo.Tests/bin" ]
  [ ! -e "$WORK_DIR/src/sdk/csharp/tests/Demo.Tests/obj" ]
  [ -f "$WORK_DIR/src/sdk/csharp/cli/bin/x" ]
}

@test "csharp without tests.txt: bin and obj still stay out of out.tar" {
  export STUB_DOTNET_MAKE_OUTPUT=1
  run_full csharp
  assert_status 0
  tar -tf "$WORK_DIR/out.tar" | grep -Fxq src/sdk/csharp/cli/bin/x
  bin_outputs_outside_cli
}

@test "go test runs go test ./... in each go.mod dir holding a _test.go at any depth" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  TEST_LANGS=go run_full go
  assert_status 0
  [ "$(calls | grep '^go test ')" = "go test ./..." ]
  jq -e '[.results[] | select(.tool == "go test") | .dir] == ["sdk/go"]' "$WORK_DIR/report.json" >/dev/null
}

@test "go test re-seeds its cache from GO_CACHE_SEED" {
  mkdir -p "$BATS_TEST_TMPDIR/seed" && : > "$BATS_TEST_TMPDIR/seed/seed-marker"
  GO_CACHE_SEED=$BATS_TEST_TMPDIR/seed STUB_GO_TEST_CACHE=$BATS_TEST_TMPDIR/gotest.ls TEST_LANGS=go run_full go
  assert_status 0
  grep -Fxq seed-marker "$BATS_TEST_TMPDIR/gotest.ls"
}

@test "go tests requested but no _test.go → failed go test entry" {
  TEST_LANGS=go run_v2 go
  assert_status 0
  jq -e '[.results[] | select(.tool == "go test")] == [{tool: "go test", dir: ".", exitCode: 1, output: "go tests requested but none under src/"}]' "$WORK_DIR/report.json" >/dev/null
}

@test "test phase runs C# first, then vitest, pytest, JUnit, go test and kotlin test" {
  export STUB_LOG=$BATS_TEST_TMPDIR/argv.log
  TEST_LANGS="typescript python java go csharp kotlin" run_full typescript python java go csharp kotlin
  assert_status 0
  [ "$(calls | tail -6 | awk '{print $1, $2}' | paste -sd, -)" = "dotnet test,vitest run,python -m,java -cp,go test,java -cp" ]
  jq -e '[.results[-6:][].tool] == ["dotnet test", "vitest", "pytest", "junit", "go test", "kotlin test"]' "$WORK_DIR/report.json" >/dev/null
}

@test "a failing test tool does not stop the later tools; script exits 0" {
  STUB_VITEST_EXIT=1 STUB_PYTEST_EXIT=1 STUB_GO_TEST_EXIT=1 TEST_LANGS="typescript python java go csharp kotlin" run_full typescript python java go csharp kotlin
  assert_status 0
  jq -e '[.results[-6:][] | {tool, exitCode}] == [{tool: "dotnet test", exitCode: 0}, {tool: "vitest", exitCode: 1}, {tool: "pytest", exitCode: 1}, {tool: "junit", exitCode: 0}, {tool: "go test", exitCode: 1}, {tool: "kotlin test", exitCode: 0}]' "$WORK_DIR/report.json" >/dev/null
}

@test "unknown name in tests.txt → script exits 64" {
  TEST_LANGS=cobol run_check typescript
  assert_status 64
}
