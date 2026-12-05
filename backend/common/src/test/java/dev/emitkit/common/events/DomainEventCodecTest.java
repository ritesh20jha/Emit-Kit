package dev.emitkit.common.events;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DomainEventCodecTest {

  private static final JsonMapper JSON = JsonMapper.builder().build();
  private static final String ID = "01HZ0000000000000000000001";
  private static final String ORG = "01HZ0000000000000000000002";
  private static final Instant OCCURRED = Instant.parse("2026-11-29T10:15:30Z");

  @Test
  void runFinished_toJson_envelopeHasFixedKeysAndNullsWritten() {
    var e =
        new RunFinished(
            "01HZ0000000000000000000001",
            "01HZ0000000000000000000002",
            Instant.parse("2026-11-29T10:15:30Z"),
            "01HZ0000000000000000000003",
            "01HZ0000000000000000000004",
            "acme/petstore-sdk",
            null,
            "SUCCESS",
            "MANUAL",
            "1.2.0",
            1234L,
            null);
    assertThat(DomainEventCodec.toJson(e))
        .isEqualTo(
            "{\"id\":\"01HZ0000000000000000000001\",\"type\":\"RunFinished\","
                + "\"orgId\":\"01HZ0000000000000000000002\",\"occurredAt\":\"2026-11-29T10:15:30Z\","
                + "\"data\":{\"runId\":\"01HZ0000000000000000000003\","
                + "\"projectId\":\"01HZ0000000000000000000004\",\"repoFullName\":\"acme/petstore-sdk\","
                + "\"specSourceId\":null,\"status\":\"SUCCESS\",\"trigger\":\"MANUAL\","
                + "\"version\":\"1.2.0\",\"durationMs\":1234,\"failureCode\":null}}");
  }

  @Test
  void everyType_roundTripsThroughFromJson() {
    List<DomainEvent> events =
        List.of(
            new RunFinished(
                ID,
                ORG,
                OCCURRED,
                "run-1",
                "proj-1",
                "acme/sdk",
                null,
                "FAILED",
                "SCHEDULED",
                null,
                null,
                "BUILD_FAILED"),
            new ApprovalRequested(ID, ORG, OCCURRED, "run-1", "proj-1", "acme/sdk", 3),
            new PrOpened(
                ID,
                ORG,
                OCCURRED,
                "run-1",
                "proj-1",
                "acme/sdk",
                42,
                "https://github.com/acme/sdk/pull/42"),
            new ReleaseTagged(ID, ORG, OCCURRED, "proj-1", "acme/sdk", "sdk/v1.2.0", "abc123", 42),
            new PublishFinished(
                ID, ORG, OCCURRED, "pub-1", "proj-1", "tgt-1", "NPM", "FAILED", null, "E_PUBLISH"),
            new InviteCreated(
                ID,
                ORG,
                OCCURRED,
                "inv-1",
                "dev@example.com",
                "ADMIN",
                "user-1",
                OCCURRED.plusSeconds(86_400)),
            new TestNotification(ID, ORG, OCCURRED, "chan-1", "user-1"));

    assertThat(events)
        .extracting(DomainEvent::type)
        .containsExactlyInAnyOrder(
            "RunFinished",
            "ApprovalRequested",
            "PrOpened",
            "ReleaseTagged",
            "PublishFinished",
            "InviteCreated",
            "TestNotification");
    for (DomainEvent e : events) {
      assertThat(DomainEventCodec.fromJson(DomainEventCodec.toJson(e))).as(e.type()).isEqualTo(e);
    }
  }

  @Test
  void inviteCreated_dataHasExactlyFiveKeys_noToken() {
    var invite =
        new InviteCreated(
            ID,
            ORG,
            OCCURRED,
            "inv-1",
            "dev@example.com",
            "EDITOR",
            "user-1",
            OCCURRED.plusSeconds(86_400));

    JsonNode root = JSON.readTree(DomainEventCodec.toJson(invite));

    assertThat(root.get("data").propertyNames())
        .containsExactly("inviteId", "email", "role", "invitedByUserId", "expiresAt");
    assertThat(root.get("data").get("expiresAt").asString()).isEqualTo("2026-11-30T10:15:30Z");
    assertThat(invite.projectId()).isNull();
  }

  @Test
  void projectId_isTheComponentForProjectEvents_andNullForOrgEvents() {
    assertThat(
            new RunFinished(
                    ID,
                    ORG,
                    OCCURRED,
                    "run-1",
                    "proj-1",
                    "acme/sdk",
                    null,
                    "SUCCESS",
                    "MANUAL",
                    null,
                    null,
                    null)
                .projectId())
        .isEqualTo("proj-1");
    assertThat(
            new ApprovalRequested(ID, ORG, OCCURRED, "run-1", "proj-1", "acme/sdk", 1).projectId())
        .isEqualTo("proj-1");
    assertThat(
            new PrOpened(ID, ORG, OCCURRED, "run-1", "proj-1", "acme/sdk", 1, "https://x/pull/1")
                .projectId())
        .isEqualTo("proj-1");
    assertThat(
            new ReleaseTagged(ID, ORG, OCCURRED, "proj-1", "acme/sdk", "sdk/v1", "abc", 1)
                .projectId())
        .isEqualTo("proj-1");
    assertThat(
            new PublishFinished(
                    ID, ORG, OCCURRED, "pub-1", "proj-1", "tgt-1", "NPM", "SUCCEEDED", null, null)
                .projectId())
        .isEqualTo("proj-1");
    assertThat(
            new InviteCreated(
                    ID, ORG, OCCURRED, "inv-1", "dev@example.com", "ADMIN", "user-1", OCCURRED)
                .projectId())
        .isNull();
    assertThat(new TestNotification(ID, ORG, OCCURRED, "chan-1", "user-1").projectId()).isNull();
  }

  @Test
  void fromJson_unknownType_throwsIllegalArgument() {
    String json =
        "{\"id\":\""
            + ID
            + "\",\"type\":\"Nope\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\",\"data\":{}}";

    assertThatThrownBy(() -> DomainEventCodec.fromJson(json))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void fromJson_missingOrgId_throwsIllegalArgument() {
    String json =
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"occurredAt\":\"2026-11-29T10:15:30Z\","
            + "\"data\":{\"channelId\":\"chan-1\",\"requestedByUserId\":\"user-1\"}}";

    assertThatThrownBy(() -> DomainEventCodec.fromJson(json))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void fromJson_ignoresUnknownKeys() {
    String json =
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\",\"extra\":1,"
            + "\"data\":{\"channelId\":\"chan-1\",\"requestedByUserId\":\"user-1\",\"extra\":true}}";

    assertThat(DomainEventCodec.fromJson(json))
        .isEqualTo(new TestNotification(ID, ORG, OCCURRED, "chan-1", "user-1"));
  }

  @Test
  void publishFinished_toJson_registryAndStatusAreEnumNames() {
    var e =
        new PublishFinished(
            ID,
            ORG,
            OCCURRED,
            "pub-1",
            "proj-1",
            "tgt-1",
            "MAVEN_CENTRAL",
            "SUCCEEDED",
            "https://repo1.maven.org/x",
            null);

    JsonNode data = JSON.readTree(DomainEventCodec.toJson(e)).get("data");

    assertThat(data.get("registry").isString()).isTrue();
    assertThat(data.get("registry").asString()).isEqualTo("MAVEN_CENTRAL");
    assertThat(data.get("status").isString()).isTrue();
    assertThat(data.get("status").asString()).isEqualTo("SUCCEEDED");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        // not JSON at all
        "{not json",
        // valid JSON, but not an object
        "[]",
        // no data object
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\"}",
        // data is not an object
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\",\"data\":[]}",
        // required data field missing
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\",\"data\":{\"channelId\":\"chan-1\"}}",
        // occurredAt is not an Instant
        "{\"id\":\""
            + ID
            + "\",\"type\":\"TestNotification\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"yesterday\",\"data\":{\"channelId\":\"chan-1\","
            + "\"requestedByUserId\":\"user-1\"}}",
        // integer field given as a string
        "{\"id\":\""
            + ID
            + "\",\"type\":\"PrOpened\",\"orgId\":\""
            + ORG
            + "\",\"occurredAt\":\"2026-11-29T10:15:30Z\",\"data\":{\"runId\":\"r\","
            + "\"projectId\":\"p\",\"repoFullName\":\"a/b\",\"prNumber\":\"42\","
            + "\"prUrl\":\"https://x/pull/42\"}}"
      })
  void fromJson_malformedEnvelope_throwsIllegalArgument(String json) {
    assertThatThrownBy(() -> DomainEventCodec.fromJson(json))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
