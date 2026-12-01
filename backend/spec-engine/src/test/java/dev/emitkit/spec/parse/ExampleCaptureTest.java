package dev.emitkit.spec.parse;

import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.spec.diff.SpecDiffer;
import dev.emitkit.spec.model.ApiModelJson;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.ParamLocation;
import dev.emitkit.spec.model.Parameter;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class ExampleCaptureTest {

  private Operation op(String id) {
    var r = new SpecParser().parse(Fixtures.read("examples.yaml"));
    assertThat(r.ok()).as("errors: %s", r.errors()).isTrue();
    return r.model().operations().stream()
        .filter(o -> o.operationId().equals(id))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void responseExample_isTheMediaTypeExample() {
    assertThat(op("listPets").responses().get("200").example())
        .isEqualTo(List.of(Map.of("name", "Rex", "age", 3)));
  }

  @Test
  void requestBodyExample_isTheFirstExamplesValue() {
    assertThat(op("createPet").requestBody().example()).isEqualTo(Map.of("name", "Fido", "age", 2));
  }

  @Test
  void parameterExample_isCaptured() {
    assertThat(op("listPets").parameters().getFirst().example()).isEqualTo(25);
  }

  @Test
  void noExample_isNullEverywhere() {
    assertThat(op("getPet").responses().get("200").example()).isNull();
    assertThat(op("getPet").parameters().getFirst().example()).isNull();
    assertThat(op("createPet").responses().get("201").example()).isNull();
  }

  @Test
  void snapshotRoundTrip_keepsExamples() {
    var model = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
    assertThat(ApiModelJson.fromJson(ApiModelJson.toJson(model))).isEqualTo(model);
  }

  @Test
  void snapshotWithoutExampleField_readsBackAsNull() {
    var model = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
    var mapper = JsonMapper.builder().build(); // tools.jackson (Jackson 3)
    var tree = mapper.readTree(ApiModelJson.toJson(model));
    tree.findParents("example").forEach(n -> ((ObjectNode) n).remove("example"));
    var legacy = ApiModelJson.fromJson(mapper.writeValueAsString(tree));
    assertThat(legacy.operations())
        .allSatisfy(o -> {
          if (o.requestBody() != null) assertThat(o.requestBody().example()).isNull();
        });
  }

  @Test
  void exampleOnlyChange_isNotASpecDiff() {
    var before = new SpecParser().parse(Fixtures.read("examples.yaml")).model();
    var after =
        new SpecParser().parse(Fixtures.read("examples.yaml").replace("Fido", "Spot")).model();
    var diff = new SpecDiffer().diff(before, after);
    assertThat(diff.added()).isEmpty();
    assertThat(diff.removed()).isEmpty();
    assertThat(diff.modified()).isEmpty();
  }

  @Test
  void oldArityConstructors_stillWork() {
    var string = new PrimitiveSchema(PrimitiveType.STRING, null, false, null);
    assertThat(new RequestBody(true, "application/json", string).example()).isNull();
    assertThat(new Response("200", null, string).example()).isNull();
    assertThat(new Parameter("id", ParamLocation.PATH, true, string, null).example()).isNull();
  }
}
