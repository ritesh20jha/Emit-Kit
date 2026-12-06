package dev.emitkit.common.events;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Converts domain events to and from the JSON envelope {@code {id, type, orgId, occurredAt, data}}.
 * The envelope is stored in {@code outbox_events.payload} and is the body of each event message.
 */
public final class DomainEventCodec {

  private static final JsonMapper JSON = JsonMapper.builder().build();

  private DomainEventCodec() {}

  /**
   * Serializes an event to its JSON envelope. Nullable {@code data} fields are written as JSON
   * null, never omitted.
   *
   * @param event the event to serialize
   * @return the envelope as one JSON object
   */
  public static String toJson(DomainEvent event) {
    ObjectNode root = JSON.createObjectNode();
    root.put("id", event.id());
    root.put("type", event.type());
    root.put("orgId", event.orgId());
    root.put("occurredAt", event.occurredAt().toString());
    root.set("data", data(event));
    return JSON.writeValueAsString(root);
  }

  /**
   * Parses an envelope produced by {@link #toJson}. Keys the codec does not know are ignored.
   * Nullable {@code data} fields may be absent or JSON null.
   *
   * @param json the envelope as one JSON object
   * @return the event
   * @throws IllegalArgumentException if the JSON is malformed, {@code type} is unknown, or a
   *     required key is missing or has the wrong JSON type
   */
  public static DomainEvent fromJson(String json) {
    JsonNode root = readObject(json);
    String type = requiredText(root, "type");
    String id = requiredText(root, "id");
    String orgId = requiredText(root, "orgId");
    Instant occurredAt = requiredInstant(root, "occurredAt");
    JsonNode data = required(root, "data");
    if (!data.isObject()) {
      throw new IllegalArgumentException("data must be a JSON object");
    }
    return switch (type) {
      case "RunFinished" ->
          new RunFinished(
              id,
              orgId,
              occurredAt,
              requiredText(data, "runId"),
              requiredText(data, "projectId"),
              requiredText(data, "repoFullName"),
              nullableText(data, "specSourceId"),
              requiredText(data, "status"),
              requiredText(data, "trigger"),
              nullableText(data, "version"),
              nullableLong(data, "durationMs"),
              nullableText(data, "failureCode"));
      case "ApprovalRequested" ->
          new ApprovalRequested(
              id,
              orgId,
              occurredAt,
              requiredText(data, "runId"),
              requiredText(data, "projectId"),
              requiredText(data, "repoFullName"),
              requiredInt(data, "breakingChangeCount"));
      case "PrOpened" ->
          new PrOpened(
              id,
              orgId,
              occurredAt,
              requiredText(data, "runId"),
              requiredText(data, "projectId"),
              requiredText(data, "repoFullName"),
              requiredInt(data, "prNumber"),
              requiredText(data, "prUrl"));
      case "ReleaseTagged" ->
          new ReleaseTagged(
              id,
              orgId,
              occurredAt,
              requiredText(data, "projectId"),
              requiredText(data, "repoFullName"),
              requiredText(data, "tag"),
              requiredText(data, "commitSha"),
              requiredInt(data, "prNumber"));
      case "PublishFinished" ->
          new PublishFinished(
              id,
              orgId,
              occurredAt,
              requiredText(data, "publishJobId"),
              requiredText(data, "projectId"),
              requiredText(data, "targetId"),
              requiredText(data, "registry"),
              requiredText(data, "status"),
              nullableText(data, "registryUrl"),
              nullableText(data, "failureCode"));
      case "InviteCreated" ->
          new InviteCreated(
              id,
              orgId,
              occurredAt,
              requiredText(data, "inviteId"),
              requiredText(data, "email"),
              requiredText(data, "role"),
              requiredText(data, "invitedByUserId"),
              requiredInstant(data, "expiresAt"));
      case "TestNotification" ->
          new TestNotification(
              id,
              orgId,
              occurredAt,
              requiredText(data, "channelId"),
              requiredText(data, "requestedByUserId"));
      default -> throw new IllegalArgumentException("unknown event type: " + type);
    };
  }

  private static ObjectNode data(DomainEvent event) {
    ObjectNode d = JSON.createObjectNode();
    switch (event) {
      case RunFinished e -> {
        d.put("runId", e.runId());
        d.put("projectId", e.projectId());
        d.put("repoFullName", e.repoFullName());
        putNullableText(d, "specSourceId", e.specSourceId());
        d.put("status", e.status());
        d.put("trigger", e.trigger());
        putNullableText(d, "version", e.version());
        putNullableLong(d, "durationMs", e.durationMs());
        putNullableText(d, "failureCode", e.failureCode());
      }
      case ApprovalRequested e -> {
        d.put("runId", e.runId());
        d.put("projectId", e.projectId());
        d.put("repoFullName", e.repoFullName());
        d.put("breakingChangeCount", e.breakingChangeCount());
      }
      case PrOpened e -> {
        d.put("runId", e.runId());
        d.put("projectId", e.projectId());
        d.put("repoFullName", e.repoFullName());
        d.put("prNumber", e.prNumber());
        d.put("prUrl", e.prUrl());
      }
      case ReleaseTagged e -> {
        d.put("projectId", e.projectId());
        d.put("repoFullName", e.repoFullName());
        d.put("tag", e.tag());
        d.put("commitSha", e.commitSha());
        d.put("prNumber", e.prNumber());
      }
      case PublishFinished e -> {
        d.put("publishJobId", e.publishJobId());
        d.put("projectId", e.projectId());
        d.put("targetId", e.targetId());
        d.put("registry", e.registry());
        d.put("status", e.status());
        putNullableText(d, "registryUrl", e.registryUrl());
        putNullableText(d, "failureCode", e.failureCode());
      }
      case InviteCreated e -> {
        d.put("inviteId", e.inviteId());
        d.put("email", e.email());
        d.put("role", e.role());
        d.put("invitedByUserId", e.invitedByUserId());
        d.put("expiresAt", e.expiresAt().toString());
      }
      case TestNotification e -> {
        d.put("channelId", e.channelId());
        d.put("requestedByUserId", e.requestedByUserId());
      }
    }
    return d;
  }

  private static void putNullableText(ObjectNode node, String key, @Nullable String value) {
    if (value == null) {
      node.putNull(key);
    } else {
      node.put(key, value);
    }
  }

  private static void putNullableLong(ObjectNode node, String key, @Nullable Long value) {
    if (value == null) {
      node.putNull(key);
    } else {
      node.put(key, value.longValue());
    }
  }

  private static JsonNode readObject(String json) {
    JsonNode root;
    try {
      root = JSON.readTree(json);
    } catch (JacksonException e) {
      throw new IllegalArgumentException("event is not valid JSON", e);
    }
    if (!root.isObject()) {
      throw new IllegalArgumentException("event must be a JSON object");
    }
    return root;
  }

  private static JsonNode required(JsonNode obj, String key) {
    JsonNode node = obj.get(key);
    if (node == null || node.isNull()) {
      throw new IllegalArgumentException("missing required key: " + key);
    }
    return node;
  }

  private static String requiredText(JsonNode obj, String key) {
    JsonNode node = required(obj, key);
    if (!node.isString()) {
      throw new IllegalArgumentException(key + " must be a string");
    }
    return node.asString();
  }

  private static @Nullable String nullableText(JsonNode obj, String key) {
    JsonNode node = obj.get(key);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isString()) {
      throw new IllegalArgumentException(key + " must be a string or null");
    }
    return node.asString();
  }

  private static int requiredInt(JsonNode obj, String key) {
    JsonNode node = required(obj, key);
    if (!node.isIntegralNumber() || !node.canConvertToInt()) {
      throw new IllegalArgumentException(key + " must be an int");
    }
    return node.asInt();
  }

  private static @Nullable Long nullableLong(JsonNode obj, String key) {
    JsonNode node = obj.get(key);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!node.isIntegralNumber() || !node.canConvertToLong()) {
      throw new IllegalArgumentException(key + " must be a long or null");
    }
    return node.asLong();
  }

  private static Instant requiredInstant(JsonNode obj, String key) {
    String text = requiredText(obj, key);
    try {
      return Instant.parse(text);
    } catch (DateTimeParseException e) {
      throw new IllegalArgumentException(key + " must be an ISO-8601 instant", e);
    }
  }
}
