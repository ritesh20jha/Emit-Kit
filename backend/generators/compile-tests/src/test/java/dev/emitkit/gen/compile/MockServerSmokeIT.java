package dev.emitkit.gen.compile;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.emitkit.gen.core.GeneratedFile;
import dev.emitkit.gen.core.GeneratorContext;
import dev.emitkit.gen.core.PackageNames;
import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.gen.mock.MockServerGenerator;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The generated mock server must pass {@code tsc --strict} for every fixture, and the petstore
 * server must boot in the toolchain image with no network and answer as its spec says. Skips when
 * the image is missing unless {@code compile-tests.required} is true, in which case it fails.
 */
class MockServerSmokeIT {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private final ToolchainContainer toolchain = new ToolchainContainer();

  @BeforeAll
  static void requireToolchain() {
    String reason = new ToolchainContainer().unavailableReason();
    if (reason == null) {
      return;
    }
    if (Boolean.getBoolean("compile-tests.required")) {
      fail("compile-tests.required=true but " + reason);
    }
    assumeTrue(false, reason);
  }

  static List<String> fixtures() {
    return FixtureSpecs.ALL;
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("fixtures")
  void generatedMockServerPassesTsc(String fixture) throws IOException {
    ToolchainContainer.Report report = toolchain.check(files(fixture), Set.of("typescript"));
    assertThat(report.results()).isNotEmpty();
    assertThat(report.results())
        .allSatisfy(result ->
            assertThat(result.exitCode())
                .as(result.tool() + " in " + result.dir() + "\n" + result.output())
                .isZero());
  }

  @Test
  void petstore_validBodyGets2xx_invalidBodyGets400_unknownRouteGets404() throws IOException {
    ToolchainContainer.ScriptResult result =
        toolchain.runScript(
            files("petstore"),
            Map.of("smoke.mjs", smokeScript()),
            "cd /work/.emitkit/mock && tsc -p . && (PORT=3100 node dist/server.js > /work/server.log 2>&1 & echo $! > /work/pid) "
                + "&& node /work/smoke.mjs; rc=$?; kill $(cat /work/pid) 2>/dev/null; cat /work/server.log >&2; exit $rc");
    assertThat(result.exitCode()).as(result.output()).isZero();

    JsonNode results = JSON.readTree(result.stdoutLastLine()).get("results");
    List<Reply> replies = new ArrayList<>();
    for (JsonNode node : results) {
      replies.add(Reply.of(node));
    }
    assertThat(replies)
        .extracting(Reply::name, Reply::status)
        .containsExactly(
            tuple("GET /pets", 200),
            tuple("GET /pets/7", 200),
            tuple("POST /pets valid", 201),
            tuple("POST /pets wrong type", 400),
            tuple("POST /pets not json", 400),
            tuple("POST /pets empty", 400),
            tuple("GET /nope", 404),
            tuple("OPTIONS /pets preflight", 204));

    assertThat(replies.get(0).mediaType()).isEqualTo("application/json");
    assertThat(JSON.readTree(replies.get(0).body()))
        .isEqualTo(JSON.readTree("[{\"id\":1,\"name\":\"string\",\"tag\":\"string\"}]"));
    assertThat(replies.get(1).mediaType()).isEqualTo("application/json");
    assertThat(JSON.readTree(replies.get(1).body()))
        .isEqualTo(JSON.readTree("{\"id\":1,\"name\":\"string\",\"tag\":\"string\"}"));
    assertThat(replies.get(2).body()).isEmpty();
    for (int i = 3; i <= 5; i++) {
      assertThat(replies.get(i).mediaType()).isEqualTo("application/problem+json");
    }
    JsonNode problem = JSON.readTree(replies.get(3).body());
    assertThat(problem.get("type").asString()).isEqualTo("about:blank");
    assertThat(problem.get("title").asString()).isEqualTo("Bad Request");
    assertThat(problem.get("status").asInt()).isEqualTo(400);
    assertThat(problem.get("errors").size()).isPositive();
    assertThat(replies.get(7).allowOrigin()).isEqualTo("*");
  }

  /**
   * One reply from smoke.mjs; the media type drops any {@code ; charset} parameter. {@code
   * allowOrigin} is the CORS allow-origin header, or null when there is none.
   */
  private record Reply(String name, int status, String mediaType, String allowOrigin, String body) {

    static Reply of(JsonNode node) {
      JsonNode type = node.get("contentType");
      String mediaType = type.isNull() ? null : type.asString().split(";")[0].trim();
      JsonNode allow = node.get("allowOrigin");
      return new Reply(
          node.get("name").asString(),
          node.get("status").asInt(),
          mediaType,
          allow.isNull() ? null : allow.asString(),
          node.get("body").asString());
    }
  }

  private static String smokeScript() throws IOException {
    try (var in = MockServerSmokeIT.class.getResourceAsStream("/mock/smoke.mjs")) {
      return new String(in.readAllBytes(), UTF_8);
    }
  }

  private static List<GeneratedFile> files(String fixture) {
    return new MockServerGenerator().generate(FixtureSpecs.load(fixture), ctx());
  }

  /**
   * Every ecosystem is named, as in {@link CompileAllFixturesIT}; the mock ignores the languages.
   */
  private static GeneratorContext ctx() {
    var names = new PackageNames("acme", "petstore-sdk", "petstore", "com.acme", "petstore-sdk");
    return new GeneratorContext(
        ".emitkit/", "1.2.3", names, List.of("typescript"), Optional.empty());
  }
}
