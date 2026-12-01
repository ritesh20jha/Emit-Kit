package dev.emitkit.gen.core;

import static dev.emitkit.spec.model.PrimitiveType.BOOLEAN;
import static dev.emitkit.spec.model.PrimitiveType.INTEGER;
import static dev.emitkit.spec.model.PrimitiveType.NUMBER;
import static dev.emitkit.spec.model.PrimitiveType.STRING;
import static org.assertj.core.api.Assertions.assertThat;

import dev.emitkit.gen.core.fixtures.FixtureSpecs;
import dev.emitkit.spec.model.AllOfSchema;
import dev.emitkit.spec.model.ArraySchema;
import dev.emitkit.spec.model.EnumSchema;
import dev.emitkit.spec.model.ObjectSchema;
import dev.emitkit.spec.model.OneOfSchema;
import dev.emitkit.spec.model.Operation;
import dev.emitkit.spec.model.PrimitiveSchema;
import dev.emitkit.spec.model.PrimitiveType;
import dev.emitkit.spec.model.RefSchema;
import dev.emitkit.spec.model.RequestBody;
import dev.emitkit.spec.model.Response;
import dev.emitkit.spec.model.Schema;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ExampleSynthesizerTest {

  @Test
  void specExampleWins_overSynthesis() {
    var body = new RequestBody(true, "application/json", prim(STRING, null), Map.of("name", "Rex"));
    assertThat(new ExampleSynthesizer(Map.of()).requestExample(op(body, Map.of())))
        .contains(Map.of("name", "Rex"));
  }

  @Test
  void requestExample_emptyWhenNoBody() {
    assertThat(new ExampleSynthesizer(Map.of()).requestExample(op(null, Map.of()))).isEmpty();
  }

  @Test
  void responseExample_usesSpecExampleThenSchemaThenEmpty() {
    var responses =
        Map.of(
            "200", new Response("200", null, prim(INTEGER, null), "given"),
            "201", new Response("201", null, prim(INTEGER, null), null),
            "204", new Response("204", null, null, null));
    var s = new ExampleSynthesizer(Map.of());
    assertThat(s.responseExample(op(null, responses), "200")).contains("given");
    assertThat(s.responseExample(op(null, responses), "201")).contains(1);
    assertThat(s.responseExample(op(null, responses), "204")).isEmpty();
    assertThat(s.responseExample(op(null, responses), "404")).isEmpty();
  }

  @Test
  void stringFormats_useFixedValues() {
    assertThat(synth("date-time")).isEqualTo("2026-01-01T00:00:00Z");
    assertThat(synth("date")).isEqualTo("2026-01-01");
    assertThat(synth("uuid")).isEqualTo("00000000-0000-4000-8000-000000000000");
    assertThat(synth("email")).isEqualTo("user@example.com");
    assertThat(synth("uri")).isEqualTo("https://example.com/");
    assertThat(synth("hostname")).isEqualTo("string");
    assertThat(synth(null)).isEqualTo("string");
  }

  @Test
  void enum_takesFirstValueAsItsType() {
    var s = new ExampleSynthesizer(Map.of());
    assertThat(s.synthesize(new EnumSchema(STRING, List.of("a", "b"), false, null))).isEqualTo("a");
    assertThat(s.synthesize(new EnumSchema(INTEGER, List.of("7", "8"), false, null))).isEqualTo(7);
    assertThat(s.synthesize(new EnumSchema(INTEGER, List.of("abc"), false, null))).isEqualTo("abc");
    assertThat(s.synthesize(new EnumSchema(STRING, List.of(), false, null))).isNull();
  }

  @Test
  void arrayHasOneItem() {
    assertThat(
            new ExampleSynthesizer(Map.of())
                .synthesize(new ArraySchema(prim(INTEGER, null), false, null)))
        .isEqualTo(List.of(1));
  }

  @Test
  void arrayOfNullSample_keepsNullItem() {
    var emptyEnum = new EnumSchema(STRING, List.of(), false, null);
    var out = new ExampleSynthesizer(Map.of()).synthesize(new ArraySchema(emptyEnum, false, null));
    assertThat(ExampleSynthesizer.toJson(out)).isEqualTo("[\n  null\n]\n");
  }

  @Test
  void primitives_integerOne_numberOnePointZero_booleanTrue() {
    var s = new ExampleSynthesizer(Map.of());
    assertThat(s.synthesize(prim(INTEGER, null))).isEqualTo(1);
    assertThat(s.synthesize(prim(NUMBER, null))).isEqualTo(1.0);
    assertThat(s.synthesize(prim(BOOLEAN, null))).isEqualTo(true);
  }

  @Test
  @SuppressWarnings("unchecked")
  void objectKeepsModelOrder() {
    var props = new LinkedHashMap<String, Schema>();
    props.put("b", prim(STRING, null));
    props.put("a", prim(INTEGER, null));
    var out =
        (Map<String, Object>)
            new ExampleSynthesizer(Map.of())
                .synthesize(new ObjectSchema(props, Set.of(), null, false, null));
    assertThat(out.keySet()).containsExactly("b", "a");
  }

  @Test
  void oneOfTakesFirstOption_allOfMergesParts() {
    var s = new ExampleSynthesizer(Map.of());
    var oneOf =
        new OneOfSchema(List.of(prim(STRING, null), prim(INTEGER, null)), null, false, null);
    assertThat(s.synthesize(oneOf)).isEqualTo("string");

    var allOf =
        new AllOfSchema(
            List.of(
                new ObjectSchema(Map.of("a", prim(STRING, null)), Set.of(), null, false, null),
                new ObjectSchema(Map.of("b", prim(INTEGER, null)), Set.of(), null, false, null)),
            false,
            null);
    var merged = s.synthesize(allOf);
    assertThat(merged).isEqualTo(Map.of("a", "string", "b", 1));
    assertThat(ExampleSynthesizer.toJson(merged))
        .isEqualTo("{\n  \"a\": \"string\",\n  \"b\": 1\n}\n");

    var emptyOneOf = new OneOfSchema(List.of(), null, false, null);
    assertThat(s.synthesize(emptyOneOf)).isNull();
  }

  @Test
  void refDepthCutAtThree() {
    // A { b: ref B }, B { a: ref A }. synthesize(ref A): A{b: B{a: A{b: B{...}}}}: three refs
    // expand, the fourth is {}.
    var a =
        new ObjectSchema(Map.of("b", new RefSchema("B", false, null)), Set.of(), null, false, null);
    var b =
        new ObjectSchema(Map.of("a", new RefSchema("A", false, null)), Set.of(), null, false, null);
    var out =
        new ExampleSynthesizer(Map.of("A", a, "B", b)).synthesize(new RefSchema("A", false, null));
    assertThat(ExampleSynthesizer.toJson(out))
        .isEqualTo("{\n  \"b\": {\n    \"a\": {\n      \"b\": {}\n    }\n  }\n}\n");
  }

  @Test
  void missingRefTarget_isEmptyMap() {
    // RefSchema("Nope") with no such schema -> {}
    var out = new ExampleSynthesizer(Map.of()).synthesize(new RefSchema("Nope", false, null));
    assertThat(out).isEqualTo(Map.of());
    assertThat(ExampleSynthesizer.toJson(out)).isEqualTo("{}\n");
  }

  @Test
  void sameSpec_sameJsonBytes() {
    var model = FixtureSpecs.load("petstore");
    var createPet =
        model.operations().stream()
            .filter(o -> o.operationId().equals("createPet"))
            .findFirst()
            .orElseThrow();
    var first =
        ExampleSynthesizer.toJson(
            new ExampleSynthesizer(model.schemas()).requestExample(createPet).orElseThrow());
    var second =
        ExampleSynthesizer.toJson(
            new ExampleSynthesizer(model.schemas()).requestExample(createPet).orElseThrow());
    assertThat(first)
        .isEqualTo(second)
        .isEqualTo("{\n  \"id\": 1,\n  \"name\": \"string\",\n  \"tag\": \"string\"\n}\n");
  }

  @Test
  void toJson_twoSpaceIndent_lfAndTrailingNewline() {
    assertThat(ExampleSynthesizer.toJson(Map.of("a", 1))).isEqualTo("{\n  \"a\": 1\n}\n");
  }

  @Test
  void leafRefBeyondDepth_stillExpands() {
    // A -> B -> C -> Code: the Code ref is the fourth ref, past the cut, but an enum is a leaf.
    var a =
        new ObjectSchema(Map.of("b", new RefSchema("B", false, null)), Set.of(), null, false, null);
    var b =
        new ObjectSchema(Map.of("c", new RefSchema("C", false, null)), Set.of(), null, false, null);
    var c =
        new ObjectSchema(
            Map.of("d", new RefSchema("Code", false, null)), Set.of(), null, false, null);
    var code = new EnumSchema(STRING, List.of("US"), false, null);
    var out =
        new ExampleSynthesizer(Map.of("A", a, "B", b, "C", c, "Code", code))
            .synthesize(new RefSchema("A", false, null));
    assertThat(ExampleSynthesizer.toJson(out))
        .isEqualTo("{\n  \"b\": {\n    \"c\": {\n      \"d\": \"US\"\n    }\n  }\n}\n");
  }

  @Test
  void oneOfDiscriminator_usesMappedValue() {
    var dog =
        new ObjectSchema(
            Map.of("petType", prim(STRING, null), "bark", prim(BOOLEAN, null)),
            Set.of(),
            null,
            false,
            null);
    var cat = new ObjectSchema(Map.of("petType", prim(STRING, null)), Set.of(), null, false, null);
    var pet =
        new OneOfSchema(
            List.of(new RefSchema("Dog", false, null), new RefSchema("Cat", false, null)),
            "petType",
            false,
            null,
            Map.of("dog", "Dog"));
    var out = new ExampleSynthesizer(Map.of("Dog", dog, "Cat", cat)).synthesize(pet);
    assertThat(out).isEqualTo(Map.of("petType", "dog", "bark", true));
  }

  @Test
  void oneOfDiscriminator_withoutMapping_usesSchemaName() {
    var dog =
        new ObjectSchema(
            Map.of("petType", prim(STRING, null), "bark", prim(BOOLEAN, null)),
            Set.of(),
            null,
            false,
            null);
    var cat = new ObjectSchema(Map.of("petType", prim(STRING, null)), Set.of(), null, false, null);
    var pet =
        new OneOfSchema(
            List.of(new RefSchema("Dog", false, null), new RefSchema("Cat", false, null)),
            "petType",
            false,
            null);
    var out = new ExampleSynthesizer(Map.of("Dog", dog, "Cat", cat)).synthesize(pet);
    assertThat(out).isEqualTo(Map.of("petType", "Dog", "bark", true));
  }

  @Test
  void allOf_laterKeyOverwrites_nonMapPartIgnored() {
    var s = new ExampleSynthesizer(Map.of());
    var overwritten =
        new AllOfSchema(
            List.of(
                new ObjectSchema(Map.of("a", prim(STRING, null)), Set.of(), null, false, null),
                new ObjectSchema(Map.of("a", prim(INTEGER, null)), Set.of(), null, false, null)),
            false,
            null);
    assertThat(s.synthesize(overwritten)).isEqualTo(Map.of("a", 1));

    var withScalar =
        new AllOfSchema(
            List.of(
                new ObjectSchema(Map.of("a", prim(STRING, null)), Set.of(), null, false, null),
                prim(STRING, null)),
            false,
            null);
    assertThat(s.synthesize(withScalar)).isEqualTo(Map.of("a", "string"));
  }

  @Test
  void urlFormat_isExampleDotCom() {
    assertThat(synth("url")).isEqualTo("https://example.com/");
  }

  @Test
  void enumValues_parseAsTheirType() {
    var s = new ExampleSynthesizer(Map.of());
    assertThat(s.synthesize(new EnumSchema(NUMBER, List.of("2.5"), false, null))).isEqualTo(2.5);
    assertThat(s.synthesize(new EnumSchema(BOOLEAN, List.of("true"), false, null))).isEqualTo(true);
    assertThat(s.synthesize(new EnumSchema(INTEGER, List.of("9999999999"), false, null)))
        .isEqualTo(9999999999L);
  }

  @Test
  void nullablePrimitive_sameAsNonNullable() {
    var nullable = new PrimitiveSchema(STRING, null, true, null);
    assertThat(new ExampleSynthesizer(Map.of()).synthesize(nullable)).isEqualTo("string");
  }

  @Test
  void shallowRef_resolvesToTargetSample() {
    var pet = new ObjectSchema(Map.of("name", prim(STRING, null)), Set.of(), null, false, null);
    var out =
        new ExampleSynthesizer(Map.of("Pet", pet)).synthesize(new RefSchema("Pet", false, null));
    assertThat(out).isEqualTo(Map.of("name", "string"));
  }

  private static Object synth(@Nullable String format) {
    return new ExampleSynthesizer(Map.of()).synthesize(prim(STRING, format));
  }

  private static PrimitiveSchema prim(PrimitiveType type, @Nullable String format) {
    return new PrimitiveSchema(type, format, false, null);
  }

  private static Operation op(@Nullable RequestBody body, Map<String, Response> responses) {
    return new Operation(
        "op", false, "POST", "/x", "t", null, null, List.of(), body, responses, List.of(), false);
  }
}
